ProjectFlow sends invitations, notification emails, and password resets through the existing Spring SMTP sender.

Production environment settings:

| Variable | Value |
| --- | --- |
| `MAIL_USERNAME` | `project.flow.norepaly@gmail.com` |
| `MAIL_PASSWORD` | The account's SMTP app password, supplied by the deployment secret store |
| `MAIL_HOST` | `smtp.gmail.com` by default |
| `MAIL_PORT` | `587` by default |
| `MAIL_FROM` | Optional authorized sender alias; defaults to `MAIL_USERNAME` |
| `INVITATION_BASE_URL` | The public HTTPS frontend URL, used for invitation and password reset links |

Keep passwords out of source control and logs. Spring reads these values from the process environment; a standalone `.env` file is not loaded automatically. SMTP authentication, required STARTTLS, and server identity verification remain enabled. SMTP protocol debugging is disabled.

The `dev` profile intentionally overrides SMTP with the loopback GreenMail capture service and a test sender. Do not activate `dev` for production Gmail delivery. The optional local capture service is defined in `docker-compose.mail.yml` and `scripts/start-dev-mail.ps1`.

Notification emails are sent after the notification transaction commits. A delivery failure is logged without message content or transport details and does not undo the in-app notification. Rolled back transactions do not send notification emails. These notification emails are not durably queued or automatically retried.

Invitation delivery failures return HTTP 503 and roll back the invitation. Password reset requests retain the same public acknowledgment for existing and unknown accounts. Reset tokens and links are never logged.

Automated delivery tests use an isolated authenticated GreenMail SMTP server, fake test credentials, and an isolated H2 database. They do not contact Gmail or deliver external email.
