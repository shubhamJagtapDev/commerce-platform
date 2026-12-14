# Triage Labels

| Canonical role | Jira label | Meaning |
| --- | --- | --- |
| needs-triage | needs-triage | Maintainer evaluation required |
| needs-info | needs-info | Waiting for missing information |
| ready-for-agent | ready-for-agent | Fully specified for agent implementation |
| ready-for-human | ready-for-human | Requires human implementation |
| wontfix | wontfix | Request will not be pursued |

Use these exact strings when a skill refers to a triage role.

Each triaged issue carries one triage-state label. Preserve unrelated
labels. Surface conflicting triage-state labels before changing them.

Labels express triage state; they do not replace Jira statuses,
issue types, or resolution fields. In particular, `wontfix` alone
does not close or resolve an issue.
