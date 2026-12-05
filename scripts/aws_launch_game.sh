#!/usr/bin/env bash
# AsyncPlus game-engine frame benchmark (gamebench), one paste in AWS CloudShell.
# Launches a c7a instance of at most 32 cores (about $1.64/hour), runs
# scripts/run_game.sh at 8, 16 and 32 cores, uploads the results to a new S3 bucket, then the
# instance terminates itself. A hard limit stops it after 90 minutes whatever happens, to cap the cost.
set -euo pipefail
RUN=${RUN:-base}   # RUN=opt runs the speed-up ladder instead of the engine comparison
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
aws iam put-role-policy --role-name "$ROLE" --policy-name write-results --policy-document \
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
git checkout claude/project-thread-z8z8ml
mvn -q -DskipTests install -pl asyncplus-processor,gamebench -am
mkdir -p results/game && lscpu > results/game/machine.txt
N=\$(nproc)
if [ "$RUN" = opt ]; then
  # the speed-up ladder (scripts/run_game_opt.sh) at 16 and 32 cores
  for c in 16 \$N; do
    SCENES="50000:false 400000:false" FRAMES=400 scripts/run_game_opt.sh \$c 3 || true
    up /var/log/asyncplus.log progress.log
  done
else
for c in 8 16 \$N; do
  # the 50,000-agent scene, every engine
  SCENES="50000:false 50000:true" FRAMES=600 scripts/run_game.sh \$c 3 -Dasyncplus.pin=true || true
  # a 400,000-agent scene for the parallel engines (single-threaded Artemis would take too long)
  ENGINES="typical expert artemis-asyncplus asyncplus" SCENES="400000:false 400000:true" FRAMES=300 \
    scripts/run_game.sh \$c 2 -Dwarmup=100 -Dasyncplus.pin=true || true
  up /var/log/asyncplus.log progress.log
done
fi
tar czf /root/cloud-results.tgz results/game
up /root/cloud-results.tgz cloud-results.tgz
up /var/log/asyncplus.log progress.log
shutdown -h now
EOF
)

# 4. Launch (default VPC; terminates itself on shutdown)
ID=$(aws ec2 run-instances --region "$REGION" --image-id "$AMI" --instance-type "$TYPE" \
  --iam-instance-profile Name="$ROLE" --instance-initiated-shutdown-behavior terminate \
  --block-device-mappings 'DeviceName=/dev/sda1,Ebs={VolumeSize=40,VolumeType=gp3,DeleteOnTermination=true}' \
  --tag-specifications "ResourceType=instance,Tags=[{Key=Name,Value=$TAG}]" \
  --user-data "$USERDATA" --query 'Instances[0].InstanceId' --output text)

cat <<EOF

Launched $ID ($TYPE) in $REGION. It runs by itself for about 45-60 minutes, then terminates.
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
