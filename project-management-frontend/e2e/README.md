The `End-to-End` workflow starts a real Spring Boot application with Java 21,
MySQL 8, Kafka 3.9.1, and Mailpit. Playwright starts Vite on port 3000 with
`VITE_API_URL=/api`, using the existing Vite HTTP and WebSocket proxies to the
backend on port 8080. No production services, repository secrets, or mocked
application requests are used. OAuth and AI configuration contain unused local
placeholders; the flow uses password authentication.

Each test registers a unique account through the API, signs in through the UI,
seeds a prerequisite project with the authenticated API, and creates a task
through the UI. It checks the task on screen after reloading and verifies its
saved project and assignee through the API. Project cleanup deletes its tasks.
The workflow removes all service containers and volumes, including test accounts.

From the frontend directory, run the existing tests and build with:

```sh
npm ci
npm test
npm run build
```

To run the browser test locally, use a disposable backend with the environment
variables listed in `.github/workflows/e2e.yml` (paths are relative to the
repository root). The services file uses MySQL port 3307 to avoid a default local
MySQL installation; ports 8080, 3000, 9092, 1025, and 8025 must also be available.
From the repository root, in a shell with those backend variables exported:

```sh
docker compose -p project-management-e2e -f project-management-frontend/e2e/services.yml up -d --wait --wait-timeout 240
cd project-management-backend
bash ./mvnw -B -ntp -DskipTests package
java -jar target/project-management-app-0.0.1-SNAPSHOT.jar
```

In a second terminal, from the frontend directory:

```sh
npx playwright install --with-deps chromium
npm run test:e2e
```

Stop the backend and remove the disposable services afterward from the repository root:

```sh
docker compose -p project-management-e2e -f project-management-frontend/e2e/services.yml down --volumes --remove-orphans
```

On CI failure, download `e2e-failure-diagnostics` from the workflow run. It contains
the HTML report, retained browser traces/video/screenshots, and backend/service
logs when available. Run `npx playwright show-report` in the frontend directory
to open a downloaded `playwright-report` directory. Generated diagnostics are
ignored by Git. Traces can contain the disposable account's login data, so
artifact retention is limited to seven days.

Both workflows run independently on relevant pull requests targeting `main`,
pushes to `main`, and manual dispatch. The frontend check runs the existing
`node:test` suite directly, and `npm test` exposes the same command locally.
There are no allowed failures or test retries.
