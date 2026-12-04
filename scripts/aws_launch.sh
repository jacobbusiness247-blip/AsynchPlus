#!/usr/bin/env bash
# AsyncPlus big-machine benchmark, one paste in AWS CloudShell.
# Launches the largest c7a instance your vCPU quota allows (192 cores if possible), runs
# scripts/cloud_run.sh on it, uploads the results to a new S3 bucket, then the instance
# terminates itself. A hard limit stops it after 5 hours whatever happens, to cap the cost.
set -euo pipefail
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
for t in 48xlarge:192 24xlarge:96 16xlarge:64 12xlarge:48 8xlarge:32 4xlarge:16 2xlarge:8; do
  size=${t%%:*}; vcpu=${t##*:}
  if [ "$QUOTA" -ge "$vcpu" ]; then TYPE="c7a.$size"; break; fi
done
if [ "$QUOTA" -lt 192 ]; then
  echo "Quota is below 192 vCPUs: asking AWS to raise it to 192 (usually approved within hours)."
  aws service-quotas request-service-quota-increase --region "$REGION" --service-code ec2 \
    --quota-code L-1216C47A --desired-value 192 >/dev/null 2>&1 || echo "  (a request may already be open)"
fi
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
shutdown -h +300                      # hard cap: 5 hours, then the instance terminates
exec > /var/log/asyncplus.log 2>&1
set -x
export DEBIAN_FRONTEND=noninteractive HOME=/root
apt-get update && apt-get install -y openjdk-21-jdk maven git numactl
snap install aws-cli --classic || { apt-get install -y unzip curl && curl -s https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip -o /tmp/a.zip && unzip -q /tmp/a.zip -d /tmp && /tmp/aws/install; }
export PATH=/snap/bin:/usr/local/bin:\$PATH
up() { aws s3 cp "\$1" "s3://$BUCKET/\$2" --region $REGION || true; }
( while true; do sleep 600; up /var/log/asyncplus.log progress.log; done ) &
cd /root && git clone https://github.com/jacobbusiness247-blip/AsynchPlus.git && cd AsynchPlus
git checkout feature/fine-grained
N=\$(nproc); LIST="1 4 16"
for c in \$((N/4)) \$((N/2)) \$N; do [ "\$c" -gt 16 ] && LIST="\$LIST \$c"; done
LIST=\$(echo \$LIST | tr ' ' '\n' | sort -n | uniq | tr '\n' ' ')
scripts/cloud_run.sh \$LIST || echo "cloud_run failed: \$?"
tar czf /root/cloud-results.tgz results/cloud-*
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

Launched $ID ($TYPE) in $REGION. It runs by itself for about 2-3 hours, then terminates.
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
