# SecMan documentation

Start with [installation](../INSTALL.md) for a new checkout or [deployment](DEPLOYMENT.md) for a production instance. For development, use the repository start scripts and the [isolated test runner](TESTING.md).

## Install and operate

- [Deployment](DEPLOYMENT.md)
- [Environment and configuration](ENVIRONMENT.md)
- [Proton Pass CLI](PASS_CLI.md)
- [AWS secrets setup](AWS_SECRETS_SETUP.md)
- [Troubleshooting](TROUBLESHOOTING.md)
- [DB connection lost runbook](DB_CONNECTION_LOST_RUNBOOK.md)
- [Compile dist setup](COMPILE_DIST_SETUP.md)
- [Apple container dev](APPLE_CONTAINER_DEV.md)
- [Docker on AWS ECS](DOCKER_AWS.md)
- [Docker AWS deploy runbook](DOCKER_AWS_DEPLOY_RUNBOOK.md)
- [Docker on AWS EKS](DOCKER_EKS.md)
- [Installation quick start](../INSTALL.md)
- [Docker deployment](../docker/README.md)
- [Local database setup](../scripts/install/db/README.md)
- [Service units](../scripts/systemd/README.md)

## Assets, vulnerabilities and reporting

- [Current asset inventory and dashboard metrics](CURRENT_ASSETS.md)
- [User access overview](USER_ACCESS_OVERVIEW.md)
- [AWS account ownership and access](AWS.md)
- [Active Directory importer](ADREAD.md)
- [AWS account workgroup linking](AWS_ACCOUNT_WORKGROUP_LINKING.md)
- [Workgroup asset sync](WORKGROUP_ASSET_SYNC.md)
- [Workgroup feature documentation](workgroup-feature-documentation.md)
- [CrowdStrike import and synchronization](CROWDSTRIKE_IMPORT.md)
- [Product exception requests across AWS accounts](PRODUCT_EXCEPTION_BATCHES.md)
- [Cyber Defence account tickets](CYBERDEF_TICKETS.md)
- [Crowdstrike vulnerability match](CROWDSTRIKE_VULNERABILITY_MATCH.md)
- [AWS asset match and clear](CLI_ASSET_MATCH_CLEAR.md)
- [GitHub repos](GITHUB_REPOS.md)
- [End-of-life tracking](EOL.md)
- [Overdue notifications](OVERDUE_NOTIFICATIONS.md)
- [User cleanup](USER_CLEANUP.md)
- [AI Buddy patch guide](AI_BUDDY.md)
- [CrowdStrike inventory repair runbook](operations/CROWDSTRIKE_INVENTORY_REPAIR.md)
- [CrowdStrike freshness monitor](../src/clinotify/README.md)

## Requirements and risk assessments

- [Requirement comments](REQUIREMENT_COMMENTS.md)
- [Requirement export templates](REQUIREMENT_EXPORT_TEMPLATES.md)
- [Public standard download](PUBLIC_STANDARD_DOWNLOAD.md)
- [Risk assessment setup](RISK_ASSESSMENT_SETUP.md)
- [AI risk assessment](AI_RISK_ASSESSMENT.md)
- [Account onboarding](ACCOUNT_ONBOARDING.md)
- [AWS account risk assessment](AWS_ACCOUNT_RISK_ASSESSMENT.md)
- [Supplier risk assessment](SUPPLIER_RISK_ASSESSMENT.md)
- [Supplier portal operations](SUPPLIER_PORTAL_OPERATIONS.md)

## Clients and integrations

- [CLI reference](CLI.md)
- [S3 user mapping import](S3_USER_MAPPING_IMPORT.md)
- [MCP client setup](MCP_CLIENT_SETUP.md)
- [MCP tools and permissions](MCP.md)
- [MCP requirement management](MCP_REQUIREMENT_MANAGEMENT.md)
- [MCP risk assessment lifecycle](MCP_RISK_ASSESSMENT_LIFECYCLE.md)
- [MCP statistics](MCP_STATISTICS.md)
- [Paperclip](PAPERCLIP.md)
- [Paperclip risk assessment automation](PAPERCLIP_RISK_ASSESSMENT_AUTOMATION.md)
- [Integration results](INTEGRATION_RESULTS.md): what the checkers send, scan states, retention
- [Post-quantum readiness](PQC_READINESS.md)
- [AWS public IPs](AWS_PUBLIC_IPS.md): import, register and scanning
- [Extension integration overview](EXTENSIONS.md)
- [Mobile relay](RELAY.md)
- [Standalone MCP client](../scripts/mcp/README.md)
- [Independent extension checkouts](../extensions/README.MD)

## Development and tests

- [Architecture](ARCHITECTURE.md)
- [Authorization rework](AUTHORIZATION_REWORK.md)
- [Race conditions](RACE_CONDITIONS.md)
- [Testing](TESTING.md)
- [Test data safety](TEST_DATA_SAFETY.md)
- [E2E exception workflow test](E2E_EXCEPTION_WORKFLOW_TEST.md)
- [Skills](SKILLS.md)
- [Skills and agents](SKILLS_AND_AGENTS.md)

## History, design and analysis

These records describe changes, proposals, or investigations at the time they were written. Use the guides above for operational instructions.

- [Changelog](CHANGELOG.md)
- [Asset overview performance plan](ASSET_OVERVIEW_PERFORMANCE_PLAN.md)
- [Risk assessment completion plan](RISK_ASSESSMENT_COMPLETION_PLAN.md)
- [Overdue notification analysis](OVERDUE_NOTIFICATION_ANALYSIS.md)
- [Extension compatibility review](EXTENSION_COMPATIBILITY_REVIEW.md)
- [Source review complexity speed](SOURCE_REVIEW_COMPLEXITY_SPEED.md)
- [Implementation plans](plans/)
- [Design records](superpowers/)
