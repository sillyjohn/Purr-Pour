---
name: Database idle cost
description: Cost constraint for idle workers and serverless PostgreSQL
---

Background work must allow PostgreSQL to become inactive when there are no customer requests or pending jobs; an always-running app server is not a reason to keep its database awake.

**Why:** The owner requested this to reduce deployment costs and make a free PostgreSQL tier practical. Frequent empty queries can consume compute even with almost no stored data.

**How to apply:** New workers should wake after committed writes, run at persisted job/retry deadlines, and recover unfinished work at startup. Keep database connection keepalives and minimum idle pools from defeating suspension. Do not replace empty polling with an equally frequent database health check. Preserve rollback safety and durable recovery; scaling beyond the current single VM needs cross-instance wakeup and takeover design rather than assuming local signals reach other replicas.
