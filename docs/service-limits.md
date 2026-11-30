# Service limits and Region availability

Only limits and availability facts the implementation relies on. Every
"checked 2026-11-25" entry was read from the linked AWS documentation page on
that date through the `aws-docs` tool. Quotas change; recheck before a larger
run. Deployment Region: **us-east-2** (moved from us-east-1 because an
organization policy denied resource creation elsewhere;
[phase-14 gate](agent-runs/phase-14/human-gate.md),
[denied-actions.txt](agent-runs/phase-14/logs/denied-actions.txt)).
The environment was destroyed on 2026-11-30; "configured" values below are those
of the repository's configuration.

## 1. Limits

### S3 Vectors

Source: [Limitations and restrictions](https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-limitations.html), checked 2026-11-25.

| Limit | Value | Where used |
|---|---|---|
| Dimension | 1 to 4,096 | configured 1024; `ServiceLimits.VectorMaxDimension` |
| Total metadata per vector | 100 KB ENHANCED, 40 KB CLASSIC | metadata policy |
| Filterable metadata per vector | 40 KB ENHANCED, 2 KB CLASSIC | ingestion keeps 2 KB on both modes |
| Filterable string value | 2 KB | `VectorServiceLimits` |
| Metadata keys per vector | 50 | `VectorServiceLimits` |
| Non-filterable keys per index | 10 | 6 declared |
| Vectors per PutVectors / DeleteVectors | 500 | batch size validated |
| Vectors per GetVectors | 100 | batch size validated |
| Top-K per QueryVectors | 10,000 | `vectorLimit` far below |
| Request payload | 20 MiB | `VectorServiceLimits` |
| Put+Delete requests per second per index | 1,000 | ingestion rate limiter |
| Vectors inserted+deleted per second per index | 2,500 | ingestion rate limiter |

The same page also lists full-text search and per-page limits that this project
does not use. Vector buckets created on or after 2026-09-30 default to ENHANCED
indexes; Terraform sets the services to ENHANCED while the code default is
CLASSIC ([infra README, mismatch 5](../infra/terraform/README.md)). That date
was recorded from AWS documentation on 2026-11-21 (Phase 07 report) and **was
not rechecked** here.

### DynamoDB

Sources: [Constraints](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/Constraints.html),
[BatchWriteItem](https://docs.aws.amazon.com/amazondynamodb/latest/APIReference/API_BatchWriteItem.html),
[Tagging](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/Tagging.html), checked 2026-11-25.

| Limit | Value | Where used |
|---|---|---|
| Item size | 400 KB | `DynamoItemLimits`; oversized job results are refused |
| Partition key / sort key | 2048 B / 1024 B | key length checks |
| BatchWriteItem | 25 operations, 16 MB, no per-item condition | batch bound 25; conditional writes are issued per item |
| Table name | 3 to 255 of `A-Za-z0-9_.-` | configuration validation |
| Tag value | up to 256 characters; letters, white space, numbers, `+ - = . _ : /` | A first apply failed on commas ([phase-14 gate](agent-runs/phase-14/human-gate.md)) |

The tagging page as read does not list `@`, which the Phase 14 repair work
order listed as allowed.

### SQS

Sources: [Message quotas](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/quotas-messages.html),
[ReceiveMessage](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/APIReference/API_ReceiveMessage.html),
[Visibility timeout](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-visibility-timeout.html), checked 2026-11-25.

| Limit | Value | Where used |
|---|---|---|
| Message size | up to 1,048,576 bytes | `SqsWorkQueue.MaxBodyBytes` |
| Messages per receive | 1 to 10 | worker `batchSize` default 1 |
| Visibility timeout | 0 s to 12 h (default 30 s) | worker default 1800 s |
| Retention | 60 s to 14 days (default 4 days) | queue 4 days, DLQ 14 days |
| In-flight messages, standard queue | about 120,000 | far above worker concurrency |

### Neptune

Sources: [Capacity scaling](https://docs.aws.amazon.com/neptune/latest/userguide/neptune-serverless-capacity-scaling.html),
[Serverless](https://docs.aws.amazon.com/neptune/latest/userguide/neptune-serverless.html),
[openCypher compliance](https://docs.aws.amazon.com/neptune/latest/userguide/feature-opencypher-compliance.html),
[Loader command](https://docs.aws.amazon.com/neptune/latest/userguide/load-api-reference-load.html),
[Limits](https://docs.aws.amazon.com/neptune/latest/userguide/limits.html), checked 2026-11-25.

| Fact | Value | Effect |
|---|---|---|
| Serverless capacity | minimum 1.0 NCU, maximum 128 NCU | configured 1 to 4 |
| Serverless engine | 1.2.0.1 or later | configured 1.4.0.0 |
| openCypher | no `shortestPath()` or `allShortestPaths()`; `LIMIT`/`SKIP` must be static | bounded variable-length templates |
| Loader queue | up to 64 queued jobs; same-Region S3 only | loader step |
| Connectivity | VPC only; SSL required | private subnets |

### Bedrock embedding model

Source: [Titan Text Embeddings models](https://docs.aws.amazon.com/bedrock/latest/userguide/titan-embedding-models.html), checked 2026-11-25.

| Limit | Value |
|---|---|
| `amazon.titan-embed-text-v2:0` input | up to 8,192 tokens or 50,000 characters |
| Output dimensions | 1,024 (default), 512, 256 |

Account request quotas (requests per minute) were **not checked**. The account
cannot invoke Bedrock at all (section 3), so the project uses Anthropic and
Voyage AI instead (instructor-approved). Those are not AWS services; their
documented limits were **not checked**. The one observed limit is in section 3.

### Application Load Balancer

Source: [Quotas](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/load-balancer-limits.html), checked 2026-11-25.

| Limit | Value | Effect |
|---|---|---|
| Condition values per rule | 5 (not adjustable) | listener rules split ([phase-14 repair-03](agent-runs/phase-14/repair-03.md)) |
| Rules per load balancer | 100 (default) | well within |

### ECS on Fargate

Source: [Task definition differences for Fargate](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/fargate-tasks-services.html), checked 2026-11-25.
Valid pairs include 512 CPU units with 1 to 4 GB and 1024 with 2 to 8 GB. The
configured sizes are 0.5 vCPU/1 GB and 1 vCPU/2 GB.

## 2. Region availability for us-east-2

| Service or feature | us-east-2 | Basis |
|---|---|---|
| Neptune | listed | [Neptune limits, Regions](https://docs.aws.amazon.com/neptune/latest/userguide/limits.html), checked 2026-11-25 |
| Neptune Serverless | listed | [Serverless constraints](https://docs.aws.amazon.com/neptune/latest/userguide/neptune-serverless.html), checked 2026-11-25 |
| Titan Text Embeddings V2, in-Region | listed | [Model card](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-amazon-titan-text-embeddings-v2.html), checked 2026-11-25. Listing is not account access |
| S3 Vectors | **documentation row not verified** (the page's table was truncated when read) | Observed instead: vector bucket and 5 indexes applied ([phase-14 gate](agent-runs/phase-14/human-gate.md)). [Regions page](https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-regions-quotas.html) |
| EMR release `emr-spark-8.1.0` | **Region availability not verified** | [Release page](https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark810-release.html), checked 2026-11-25: Spark 4.1.1, Scala 2.13.17, matching the build. No job has run on EMR: the 2026-11-29 cluster terminated at creation (section 3). Whether the release runs the jobs is unverified |
| ECS, ECR, DynamoDB, SQS, ALB, KMS, Secrets Manager, CloudWatch, S3 | **not checked in documentation** | Observed: applied in us-east-2 ([phase-14 gate](agent-runs/phase-14/human-gate.md)) |
| Step Functions | **not checked** in documentation | only with `enable_emr`; the 2026-11-29 plan created its IAM role; no successful execution recorded |

## 3. Account restrictions observed (not documented quotas)

| Restriction | Evidence |
|---|---|
| Resource creation denied outside the permitted Region by organization policy | [denied-actions.txt](agent-runs/phase-14/logs/denied-actions.txt) |
| Free account plan rejected the Neptune engine and backup retention; upgraded to Paid | [phase-14 gate](agent-runs/phase-14/human-gate.md) |
| Bedrock `authorizationStatus: NOT_AUTHORIZED` for Titan Embed V2, Cohere Embed v4 and Nova Micro in us-east-1, us-east-2 and us-west-2; `InvokeModel` returns `ValidationException: Operation not allowed`; IAM and organization policy simulation says allowed | [bedrock-evidence.txt](agent-runs/phase-15/bedrock-evidence.txt) |

Observed 2026-11-29:

| Restriction | Evidence |
|---|---|
| EMR service role lacks `ec2:CreateVpcEndpoint`; cluster `TERMINATED_WITH_ERRORS` | [status](agent-runs/phase-16-partB/raw/emr-failure-j-009638610IM4DPX6TO6E.json) |
| Account spend limit paused resources, with the limit at 44 USD and the forecast at 70.53 USD (whether forecast or actual spend triggered it is not verified); `rds:StartDBCluster` denied by the pause SCP; limit raised to 50 USD about 16:00 CST and set back to 44 USD after cleanup on 2026-11-30 | operator-reported, [later-operator-facts](../experiments/evaluation/later-operator-facts/partB-83eadcc-20261129T215651Z.json) (raise to 50 USD only); the start denial also in [human-notes.md](agent-runs/phase-16-partB/human-notes.md) |
| Voyage HTTP 429; operator attributes it to a free-tier limit of 3 requests and 10,000 tokens per minute | operator-reported, [later-operator-facts](../experiments/evaluation/later-operator-facts/partB-83eadcc-20261129T215651Z.json) |
| Neptune could not reach S3: its security group had no egress rule (a project configuration defect, not a service limit) | operator-reported, [INC-20261129](incidents/INC-20261129-cloud-window.md) |
| DynamoDB load about 2,000 items per minute from one laptop client (a client rate, not a service limit) | operator-reported, [human-notes.md](agent-runs/phase-16-partB/human-notes.md) |

## 4. Not checked

IAM quotas, ECS service quotas and Fargate vCPU quota, CloudWatch Logs limits,
Secrets Manager and KMS deletion windows (the infra README states 7 and 30
days), S3 request-rate limits, and service pricing. Per-service cost estimates
elsewhere in the repository are unverified; the only billed figures are the
account totals in
[final report section 20](../reports/final-report.md#20-cost-analysis).
