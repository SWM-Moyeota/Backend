#!/bin/bash
set -e
# load-env.sh 는 저장소(infra/ec2)가 원본이고 appspec.yml 이 배포 묶음에서 /opt/moyeota/bin 으로 복사한다.
chmod +x /opt/moyeota/bin/load-env.sh
/opt/moyeota/bin/load-env.sh
