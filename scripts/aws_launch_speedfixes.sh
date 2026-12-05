#!/usr/bin/env bash
# AsyncPlus library speed fixes (PR 5) before/after at 16 and 32 cores, one paste in AWS CloudShell.
# Launches a c7a instance of at most 32 cores (about $1.64/hour), builds the old code (d81b570)
# and the new code (claude/project-thread-dxtq5o), runs scripts/run_speedfixes.sh at 16 and 32
# cores, uploads the results to a new S3 bucket, then the instance terminates itself. A hard
# limit stops it after 90 minutes whatever happens, to cap the cost at about $2.50.
set -euo pipefail
MODE=${MODE:-compare}   # MODE=settings: 32 cores only, the new code with each idle setting turned off
REGION=${AWS_REGION:-$(aws configure get region || echo us-east-1)}
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
TAG=asyncplus-bench
echo "Region $REGION, account $ACCOUNT"

# 1. vCPU quota for standard on-demand instances (c7a is in that family)
QUOTA=$(aws service-quotas get-service-quota --region "$REGION" --service-code ec2 --quota-code L-1216C47A \
  --query 'Quota.Value' --output text 2>/dev/null || echo 0)
QUOTA=${QUOTA%.*}
echo "On-demand standard vCPU quota: $QUOTA"
TYPE=""
for t in 8xlarge:32 4xlarge:16; do
  size=${t%%:*}; vcpu=${t##*:}
  if [ "$QUOTA" -ge "$vcpu" ]; then TYPE="c7a.$size"; break; fi
done
if [ -z "$TYPE" ]; then
  echo "Quota too small for any useful size. Re-run this script once the increase is approved."; exit 1
fi
echo "Instance type: $TYPE"

# 2. S3 bucket for the results, and a role that lets the instance write only to it
BUCKET="asyncplus-results-$ACCOUNT-$(date +%s)"
if [ "$REGION" = us-east-1 ]; then aws s3api create-bucket --bucket "$BUCKET" >/dev/null
else aws s3api create-bucket --bucket "$BUCKET" --create-bucket-configuration LocationConstraint="$REGION" >/dev/null; fi
ROLE=$TAG-role
if ! aws iam get-role --role-name "$ROLE" >/dev/null 2>&1; then
  aws iam create-role --role-name "$ROLE" --assume-role-policy-document \
    '{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"Service":"ec2.amazonaws.com"},"Action":"sts:AssumeRole"}]}' >/dev/null
  aws iam create-instance-profile --instance-profile-name "$ROLE" >/dev/null
  aws iam add-role-to-instance-profile --instance-profile-name "$ROLE" --role-name "$ROLE"
fi
# its own policy name: another run (the game benchmark) may be using the same role with its own bucket
aws iam put-role-policy --role-name "$ROLE" --policy-name "write-$BUCKET" --policy-document \
  "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\",\"Action\":\"s3:PutObject\",\"Resource\":\"arn:aws:s3:::$BUCKET/*\"}]}"
echo "Waiting 15 s for the new role to propagate..."; sleep 15

# 3. What the instance runs at boot
AMI=$(aws ssm get-parameter --region "$REGION" \
  --name /aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id --query Parameter.Value --output text)
USERDATA=$(cat <<EOF
#!/bin/bash
shutdown -h +90                       # hard cap: 90 minutes, then the instance terminates (about \$2.50 on c7a.8xlarge)
exec > /var/log/asyncplus.log 2>&1
set -x
export DEBIAN_FRONTEND=noninteractive HOME=/root
apt-get update && apt-get install -y openjdk-21-jdk maven git numactl python3
snap install aws-cli --classic || { apt-get install -y unzip curl && curl -s https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip -o /tmp/a.zip && unzip -q /tmp/a.zip -d /tmp && /tmp/aws/install; }
export PATH=/snap/bin:/usr/local/bin:\$PATH
up() { aws s3 cp "\$1" "s3://$BUCKET/\$2" --region $REGION || true; }
( while true; do sleep 600; up /var/log/asyncplus.log progress.log; done ) &
cd /root && git clone https://github.com/jacobbusiness247-blip/AsynchPlus.git && cd AsynchPlus
git checkout claude/project-thread-dxtq5o
git worktree add /root/base d81b570
mvn -q -DskipTests package
( cd /root/base && mvn -q -DskipTests package )
mkdir -p results/speedfixes && lscpu > results/speedfixes/machine.txt
N=\$(nproc)
if [ "$MODE" = settings ]; then
  # which big-machine idle setting causes the slowdowns: the new code with each one off
  FINE_GAME_ONLY=1 VARIANTS="nojoinsleep=-Dasyncplus.joinSleep=false;allspin=-Dasyncplus.minSpinners=64;both=-Dasyncplus.joinSleep=false -Dasyncplus.minSpinners=64" \
    BASE=/root/base scripts/run_speedfixes.sh \$N 3 || true
else
for c in 16 \$N; do
  BASE=/root/base scripts/run_speedfixes.sh \$c 3 || true
  up /var/log/asyncplus.log progress.log
done
fi
tar czf /root/cloud-results.tgz results/speedfixes
up /root/cloud-results.tgz cloud-results.tgz
up /var/log/asyncplus.log progress.log
shutdown -h now
EOF
)

# 4. Launch (default VPC; terminates itself on shutdown). If the game benchmark's instance is still
# running and the vCPU quota is 32, this fails with VcpuLimitExceeded: run it again once that one ends.
ID=$(aws ec2 run-instances --region "$REGION" --image-id "$AMI" --instance-type "$TYPE" \
  --iam-instance-profile Name="$ROLE" --instance-initiated-shutdown-behavior terminate \
  --block-device-mappings 'DeviceName=/dev/sda1,Ebs={VolumeSize=40,VolumeType=gp3,DeleteOnTermination=true}' \
  --tag-specifications "ResourceType=instance,Tags=[{Key=Name,Value=$TAG}]" \
  --user-data "$USERDATA" --query 'Instances[0].InstanceId' --output text)

cat <<EOF

Launched $ID ($TYPE) in $REGION. It runs by itself for about 60-80 minutes, then terminates.
Results bucket: $BUCKET

Check progress (updated every 10 minutes):
  aws s3 cp s3://$BUCKET/progress.log - | tail -20
When cloud-results.tgz appears in 'aws s3 ls s3://$BUCKET/', make a download link:
  aws s3 presign s3://$BUCKET/cloud-results.tgz --expires-in 43200
and paste that link in the AsyncPlus thread soon (it stops working when this CloudShell
session's credentials expire). Or download the file itself: run
  aws s3 cp s3://$BUCKET/cloud-results.tgz .
then Actions > Download file in CloudShell, and upload it in the thread. To stop early and stop paying:
  aws ec2 terminate-instances --region $REGION --instance-ids $ID
EOF
