/** Cloudflare bindings, variables and secrets available to the Worker. */
export interface Env {
  // Bindings
  MEDIA_BUCKET: R2Bucket;
  USER_HUB: DurableObjectNamespace;

  // Plain variables (wrangler.toml [vars])
  ENVIRONMENT: string;
  FIREBASE_PROJECT_ID: string;
  ADMIN_EMAILS?: string;
  PUBLIC_BASE_URL?: string;

  // Secrets (wrangler secret put / GitHub Actions)
  DATABASE_URL: string;
  MEDIA_SIGNING_SECRET: string;
  FCM_SERVICE_ACCOUNT_JSON?: string;
}
