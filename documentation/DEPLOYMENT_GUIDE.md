# Social Void: deployment guide (phone only, no coding)

This guide takes you from an empty setup to a working app on your phone. You don't need a computer. GitHub does all the building and deploying for you.

You do every step in your phone's web browser. Some settings pages are hidden in the GitHub mobile app, so use the browser for GitHub too.

> **Tip:** On GitHub's settings pages, turn on **"Desktop site"** in your browser menu (Chrome: ⋮ → *Desktop site*). The menus described below will then appear as written.

---

## What you'll end up with

| Piece | Where it runs | Cost |
|---|---|---|
| Backend API, real-time chat and media storage | Cloudflare (Workers, Durable Objects, R2) | Free plan |
| Database | Layerbase (PostgreSQL) | Free plan |
| Sign-in and push notifications | Google Firebase | Free (Spark plan) |
| Building the APK and deploying the backend | GitHub Actions | Free for public repositories |

There are three environments: **dev**, **staging** and **production**. Each one has its own database, storage, secrets and URL.

**To get started you only need `production`.** You can add dev and staging later in the same way. If dev isn't set up, its automatic deploy is skipped and you'll see a warning, not an error.

---

## Part 1: Create the accounts

1. **Cloudflare:** sign up at <https://dash.cloudflare.com/sign-up>.
2. **Firebase:** sign in with your Google account at <https://console.firebase.google.com>.
3. **Layerbase:** sign up at Layerbase and choose the free plan.
4. **GitHub:** you already have this. Your code is at `https://github.com/FarhanIshtiaqSoumik/app-social-void`.

---

## Part 2: Database (Layerbase)

1. In Layerbase, **create a new PostgreSQL database**. Name it `social-void-production`.
2. Open the database and find its **connection string**. It's also called a *connection URL* or *URI*. It looks like this:
   `postgresql://USER:PASSWORD@HOST:5432/DBNAME?sslmode=require`
3. Copy it and keep it somewhere private for a few minutes. You'll paste it into GitHub in Part 6 as `DATABASE_URL`.
   - If the string has no `sslmode=` part, that's fine. The backend always uses SSL.

Things to know about the free database:
- It **goes to sleep after 15 minutes without use**. The first request after that takes a few seconds while it wakes up. The app shows "Connecting…" and retries on its own.
- It has a 5 GB limit and 20 connections. The backend uses very few connections.
- The backend never sends keep-alive pings, so the database sleeps whenever nobody is using the app. That's required by the free plan.
- You never create tables yourself. The deploy workflow applies the database migrations automatically.

For dev and staging later, create one database each and keep their connection strings separate.

---

## Part 3: Cloudflare

### 3.1 Choose your workers.dev subdomain
1. Open the Cloudflare dashboard → **Workers & Pages**.
2. The first time, it asks you to pick a **workers.dev subdomain**, for example `farhan`. Confirm it.
   Your production API will be at `https://social-void-api.<subdomain>.workers.dev`.

### 3.2 Turn on R2 (media storage)
1. In the dashboard, go to **R2 Object Storage**.
2. Tap **Enable R2** or **Purchase R2 Plan** and choose the **free tier**, which includes 10 GB.
   Cloudflare may ask for a payment method even on the free tier. You won't be charged while you stay inside the free limits.
3. You don't need to create a bucket. The deploy workflow creates `social-void-media-production` for you.

### 3.3 Find your Account ID
On **Workers & Pages** → **Overview**, the right side shows **Account ID**. Copy it. This is `CLOUDFLARE_ACCOUNT_ID`.

### 3.4 Create an API token
1. Tap your profile icon → **My Profile** → **API Tokens** → **Create Token**.
2. Next to **Edit Cloudflare Workers**, tap **Use template**.
3. Make sure these permissions are in the list. Add any that are missing with **+ Add more**:
   - Account → **Workers Scripts** → Edit
   - Account → **Workers R2 Storage** → Edit
   - Account → **Account Settings** → Read
   - Account → **Account Analytics** → Read *(used by the daily usage alerts)*
   - User → **User Details** → Read
4. Under **Account Resources**, choose your account. Under **Zone Resources**, you can choose *All zones*.
5. Tap **Continue to summary** → **Create Token**, then copy the token. **It's shown only once.** This is `CLOUDFLARE_API_TOKEN`.

---

## Part 4: Firebase (sign-in and push)

### 4.1 Create the project
1. In <https://console.firebase.google.com>, tap **Add project** and name it, for example `social-void`.
   You can turn Google Analytics off.
2. Note the **Project ID**, shown under the project name and in ⚙️ **Project settings**. This is `FIREBASE_PROJECT_ID`.

### 4.2 Turn on the sign-in methods
Go to **Build → Authentication → Get started → Sign-in method**:

1. **Email/Password:** enable it and save. Leave "Email link (passwordless)" off.
2. **Google:** enable it, choose a support email and save.
   Then open Google again. Under **Web SDK configuration**, copy the **Web client ID**, which ends in `.apps.googleusercontent.com`. This is `SV_GOOGLE_WEB_CLIENT_ID`.
3. **GitHub:**
   1. Tap GitHub → enable it. Copy the **callback URL** it shows, which looks like `https://social-void.firebaseapp.com/__/auth/handler`.
   2. In another tab, open <https://github.com/settings/developers> → **OAuth Apps** → **New OAuth App** and fill in:
      - Application name: `Social Void`
      - Homepage URL: `https://<your-project-id>.firebaseapp.com`
      - Authorization callback URL: *paste the callback URL from Firebase*
   3. Tap **Register application** → **Generate a new client secret**.
   4. Copy the **Client ID** and **Client secret** into the GitHub provider in Firebase and save.

Email verification and password-reset emails use Firebase's built-in templates. You can change their wording under **Authentication → Templates**.

### 4.3 Add the Android app
1. Go to ⚙️ **Project settings → General → Your apps** → tap the **Android** icon.
2. Fill in:
   - Package name: **`com.socialvoid.app`** (it must be exactly this)
   - App nickname: `Social Void`
   - Skip the SHA-1 for now. You'll add it in Part 5.
3. Tap **Register app**, then **Download google-services.json**. Open the file on your phone with any text viewer, or the Files app's preview, and copy these values:

| In google-services.json | GitHub variable name |
|---|---|
| `"mobilesdk_app_id"` (looks like `1:1234567890:android:abc…`) | `SV_FIREBASE_APP_ID` |
| `"current_key"` under `api_key` (starts with `AIza`) | `SV_FIREBASE_API_KEY` |
| `"project_number"` | `SV_FIREBASE_SENDER_ID` |
| `"project_id"` | `SV_FIREBASE_PROJECT_ID` |
| `"storage_bucket"` | `SV_FIREBASE_STORAGE_BUCKET` |

You can skip the remaining Firebase setup screens. The app reads these values from GitHub variables, so the json file never goes into the code.

### 4.4 Push notifications key (optional but recommended)
1. Go to ⚙️ **Project settings → Service accounts → Generate new private key → Generate key**.
   A `.json` file downloads.
2. Open it, select **all** of the text and copy it. This is the `FCM_SERVICE_ACCOUNT_JSON` secret.
   Keep this file private, and delete it from your phone after Part 6.

Without this key the app still works. Push notifications just won't arrive when the app is closed.

---

## Part 5: The app signing key (made by GitHub for you)

Android only installs updates that are signed with the same key. You'll create that key once, on GitHub's servers. It goes straight into a secret and is never shown anywhere.

### 5.1 Create a one-time setup token
1. Open <https://github.com/settings/personal-access-tokens/new>. This creates a **fine-grained token**.
2. Fill in:
   - Token name: `social-void-setup`, expiration **7 days**
   - Repository access: **Only select repositories** → `app-social-void`
   - Permissions → Repository permissions:
     - **Secrets** → *Read and write*
     - **Environments** → *Read and write*
3. Tap **Generate token** and copy it.
4. Open your repository → **Settings → Secrets and variables → Actions → Secrets** tab → **New repository secret**:
   - Name: `SETUP_TOKEN`
   - Secret: *paste the token*

### 5.2 Create the production environment
1. Go to your repository → **Settings → Environments → New environment**.
2. Name it **`production`** and tap **Configure environment**.
3. Leave it empty for now. You'll fill it in Part 6.

### 5.3 Run the key generator
1. Open your repository → **Actions** → **Generate signing key** (left list) → **Run workflow** → **Run workflow**.
2. Wait about a minute for the green tick, then open the run.
   The summary shows two lines, `SHA1: …` and `SHA256: …`.
3. In Firebase → ⚙️ **Project settings → Your apps → Social Void (Android)** → **Add fingerprint**, paste the **SHA1**. Repeat with the **SHA256**.
   Google sign-in needs this.

The workflow saved `SV_KEYSTORE_BASE64`, `SV_KEYSTORE_PASSWORD`, `SV_KEY_ALIAS` and `SV_KEY_PASSWORD` into the production environment.

You can now delete the `SETUP_TOKEN` secret. If you run the generator again, it won't replace an existing key unless you tick *Replace existing key*.

> ⚠️ Never replace the key after you've shared an APK. Phones with the old version won't accept updates signed with a new key, and people would have to uninstall first.

---

## Part 6: Put the settings into GitHub

Go to your repository → **Settings → Environments → production**.

### 6.1 Environment secrets (private)
Tap **Add environment secret** for each of these:

| Name | Value | Required |
|---|---|---|
| `CLOUDFLARE_API_TOKEN` | Token from Part 3.4 | ✅ |
| `CLOUDFLARE_ACCOUNT_ID` | Account ID from Part 3.3 | ✅ |
| `DATABASE_URL` | Connection string from Part 2 | ✅ |
| `FCM_SERVICE_ACCOUNT_JSON` | Entire JSON from Part 4.4 | optional (push) |
| `MEDIA_SIGNING_SECRET` | A long random string | optional; generated automatically if empty |
| `SV_KEYSTORE_BASE64`, `SV_KEYSTORE_PASSWORD`, `SV_KEY_ALIAS`, `SV_KEY_PASSWORD` | Added by Part 5 | ✅ (already there) |

### 6.2 Environment variables (not secret)
Tap **Add environment variable** for each of these:

| Name | Value | Required |
|---|---|---|
| `FIREBASE_PROJECT_ID` | Firebase Project ID (Part 4.1) | ✅ |
| `SV_FIREBASE_PROJECT_ID` | Same Project ID | ✅ |
| `SV_FIREBASE_APP_ID` | From google-services.json | ✅ |
| `SV_FIREBASE_API_KEY` | From google-services.json | ✅ |
| `SV_FIREBASE_SENDER_ID` | From google-services.json | ✅ |
| `SV_FIREBASE_STORAGE_BUCKET` | From google-services.json | recommended |
| `SV_GOOGLE_WEB_CLIENT_ID` | Web client ID (Part 4.2) | for Google sign-in |
| `PUBLIC_BASE_URL` | `https://social-void-api.<subdomain>.workers.dev` | recommended |
| `SV_API_BASE_URL` | Same URL as `PUBLIC_BASE_URL` | recommended* |
| `ADMIN_EMAILS` | Your email address, for moderator access (comma-separate several) | optional |

\* If you leave `SV_API_BASE_URL` empty, the release workflow uses the URL it just deployed to.

> The Firebase API key and app ID aren't secrets. Every Android app contains them, and Firebase protects your project with its own rules. No real secret ever goes into the APK: database, Cloudflare and signing keys stay on GitHub and Cloudflare only.

### 6.3 Optional: protect production
In the same environment page you can tick **Required reviewers** and add yourself. GitHub will then ask you to approve every production deploy.

---

## Part 7: Deploy the backend

The production backend is deployed automatically each time you make a release (Part 8). To deploy it on its own, or to test your setup first:

1. Go to **Actions → Deploy backend → Run workflow**, choose **production**, then **Run workflow**.
2. The run:
   1. checks your settings and lists exactly what's missing, if anything,
   2. runs the backend tests,
   3. creates the R2 bucket,
   4. applies database migrations (it never deletes data),
   5. deploys the Worker,
   6. uploads secrets to Cloudflare,
   7. calls `/api/v1/health`.
3. When it's green, open the run summary. It shows your **API base URL** and the health result.
   You can also open `https://social-void-api.<subdomain>.workers.dev/api/v1/health` in your browser. It should show `"status":"ok"`.

The first health check can take up to a minute while the database wakes up. The workflow keeps retrying until then.

**Environments:**
- **dev** deploys automatically whenever code changes in `backend/` on the `main` branch, once a `dev` environment with its own secrets exists.
- **staging** deploys only when you run it manually.
- **production** deploys manually or with every release.

---

## Part 8: Make a new APK release

1. Go to **Actions → Release → Run workflow**.
2. Type a **version**, like `1.0.0`. Every new release needs a higher number: `1.0.1`, `1.1.0`, `2.0.0` …
3. Leave **Deploy the backend to production first** ticked, then tap **Run workflow**.
4. Wait about 10–15 minutes. The workflow:
   1. deploys the backend,
   2. runs the unit tests,
   3. builds a **signed release APK** and an **AAB** (the format Google Play needs),
   4. publishes them on the **Releases** page with a checksum file.
5. Open the repository's **Releases** page (on the main repo page, under *Releases*) → the newest version → download **`social-void-<version>.apk`**.
6. Open the downloaded file. If Android asks, allow your browser to *install unknown apps*, then tap **Install**.

**Another way to start a release:** push a tag like `v1.2.0`. On GitHub's website: **Releases → Draft a new release → Choose a tag → type `v1.2.0` → Create new tag → Publish release**. The workflow then attaches the APK and AAB to that release.

**Debug builds:** every push that changes `android/` also builds a debug APK. Find it under **Actions → Android CI →** the run → **Artifacts**. To point debug builds at a server, add the same `SV_*` values as **repository** variables (**Settings → Secrets and variables → Actions → Variables**). Release builds are the ones meant for real use.

---

## Part 9: Adding dev and staging later

Repeat Parts 2, 4 (optional) and 6 for each environment:

1. Create a new database for it.
2. Create a GitHub environment named exactly `dev` or `staging`.
3. Add its own `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`, `DATABASE_URL` and `FIREBASE_PROJECT_ID`.
   - Use a separate Firebase project if you want fully separate users.
   - `PUBLIC_BASE_URL` is `https://social-void-api-dev.<subdomain>.workers.dev` or `https://social-void-api-staging.<subdomain>.workers.dev`.

Each environment gets its own Worker (`social-void-api-dev`, `social-void-api-staging`, `social-void-api`) and its own R2 bucket.

---

## Part 10: Usage alerts and staying inside the free plans

The **Usage alerts** workflow runs every day at 03:20 UTC. It checks:
- yesterday's Worker and Durable Object requests (limit 100,000/day each),
- R2 storage (10 GB),
- database size (5 GB) and connections (20).

When something passes **70 %, 85 % or 95 %**, the run **fails** and GitHub notifies you by email and in the GitHub app. To make sure you receive these, check **GitHub → Settings → Notifications → Actions** and enable *"Send notifications for failed workflows only"*.

The run summary shows a table with every value. See [OPERATIONS.md](OPERATIONS.md) for what to do at each level.

---

## Troubleshooting

| What you see | What to do |
|---|---|
| A workflow says *"Environment 'production' is not set up yet. Missing: …"* | Add exactly the listed secrets/variables in **Settings → Environments → production**. Names are case-sensitive. |
| Deploy fails at *"Create the R2 media bucket"* or *"Deploy Worker"* with an authentication error | The Cloudflare token is missing a permission (Part 3.4), or R2 isn't enabled (Part 3.2). |
| Deploy fails at *"Apply database migrations"* | Check `DATABASE_URL`. The database may also be waking up; run the workflow again. |
| Health check returns 503 `DATABASE_UNAVAILABLE` | The database is waking up or the URL is wrong. Wait a minute and open `/api/v1/health` again. |
| The app shows *"This build isn't configured"* | The APK was built without the `SV_*` variables. Add them (Part 6.2) and make a new release. |
| Google sign-in says no account or fails | Add the SHA1/SHA256 fingerprints (Part 5.3) and `SV_GOOGLE_WEB_CLIENT_ID`, then make a new release. |
| GitHub sign-in fails | Check the GitHub OAuth app's callback URL matches the one in Firebase exactly. |
| Release fails with *"Release not configured"* | It lists the missing values. Usually the signing key (Part 5) or the Firebase variables. |
| *"App not installed"* when updating | The new APK was signed with a different key. Uninstall the old app first. This only happens if the key was replaced. |
| No push notifications | Add `FCM_SERVICE_ACCOUNT_JSON` (Part 4.4), redeploy, and allow notifications in the app (Settings → Notifications). |
