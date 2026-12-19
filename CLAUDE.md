# Auris — rules for Claude workers

You are a WORKER on Auris, an aesthetic-surgery marketplace (patients ↔ vetted surgeons).
- **Report back, don't merge.** Work on a branch. Push it and open a PR only if your brief allows it; never push or merge `main` (pushing main deploys to production). Send the controller a plain-English summary: what changed, what could break, how to undo.
- Read `../_controller/auris/TASTE.md` and `DECISIONS.md` before starting.
- If the brief can't be done as agreed, or you find a materially better way: STOP and send a 2-line "change of plan?" message. Don't improvise.

## Hard rules
- Never commit backend `conf/application.conf` with real values: it holds local secrets. Stage specific hunks only. Never print secret values.
- Never invent testimonials, stats, credentials, addresses or claims. Placeholder copy must be obviously placeholder and flagged.
- WCAG AA: contrast, labelled controls, keyboard access. Add a test for new interactive UI.
- Production is separate from dev. Never run migrations, seeds or writes against prod. The dev backend uses a shared Neon dev DB, so don't create rows there you won't clean up.
- Schema change = a new evolution file. Prod has `EVOLUTIONS_AUTO_APPLY=false`, so call it out in the summary.
- Deploy order: backend before frontend.

## Commands
- Frontend: `npm run build`, `npm test`, `npm run lint` (CI runs all three)
- Backend: `sbt test` (needs local Postgres 16: `net start postgresql-x64-16` from an admin terminal)
