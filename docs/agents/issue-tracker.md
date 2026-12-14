# Issue Tracker

Work items live in the Jira Commerce project, with keys such as
`COM-123`. GitHub hosts source code and pull requests.

## Working with issues

- Use the connected Jira tools. Resolve the Commerce project and
  inspect its configuration before mutations; do not invent fields,
  issue types, statuses, or assignees.
- Search existing work before creating an issue.
- Read acceptance criteria and linked approved sources before
  implementation. Follow `docs/product/AGENTS.md` for product and
  delivery work.
- Follow `docs/development/github-jira-workflow.md` for branch,
  commit, PR, and delivery-status conventions.
- Interpret `COM-123` as a Jira key. Clarify an ambiguous bare `#123`
  rather than assuming it identifies a Jira item.
- Map triage categories to configured Jira issue types after
  inspecting the project. Triage labels are defined separately in
  `triage-labels.md`.
- Keep Jira workflow status separate from triage labels. Applying a
  label does not transition, resolve, or complete a work item.

Jira is the delivery execution system. Notion holds approved product
knowledge; the repository holds technical artifacts and validation
evidence. Link these sources rather than creating parallel backlogs.
