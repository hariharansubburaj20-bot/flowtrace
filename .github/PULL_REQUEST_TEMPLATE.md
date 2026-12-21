## Summary
Describe what changed and why.

## Checklist
- [ ] SDK / Backend unit tests pass (`./mvnw -B clean verify`)
- [ ] PostgreSQL 16 Testcontainers IT passes (if schema, RLS, or audit logs changed)
- [ ] Frontend build & tests pass (`npm run build && npm test`)
- [ ] Multi-tenant isolation, sensitive-data masking, and audit logging preserved
- [ ] No payment gateway, billing, or subscription logic introduced (`R5`)
- [ ] `CHANGELOG.md` / `docs/` updated (if user-facing or operational behavior changed)
