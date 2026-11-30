# Heroku and PostgreSQL

## Public Ghaith pages and custom domain

The backend serves public pages at `/ghaith`, `/ghaith/privacy`, and
`/ghaith/terms`, independently of admin and mobile authentication. These also
work on the existing Heroku hostname while custom DNS is being connected.

On 2026-11-30, `iredox.tech` was added to Heroku app `ghaith` and automated
certificate management was enabled. Its assigned DNS target is
`computational-urial-avbnf0shfamec3ok1hwwy0g2.herokudns.com`.
For Cloudflare, create a DNS-only CNAME at `@` pointing to that target;
Cloudflare flattens apex CNAMEs. Keep proxying off while Heroku validates the
domain and issues its certificate. Do not use fixed Heroku IP addresses.

The Cloudflare Free zone now contains the DNS-only apex CNAME and Google's
ownership-verification TXT record. Its assigned nameservers are
`sreeni.ns.cloudflare.com` and `tim.ns.cloudflare.com`. The domain still needs
its Get.tech registrar nameservers switched to those two nameservers. The scan
found no existing DNS records to import. Google domain ownership verification and OAuth branding URLs can be
completed after DNS and HTTPS work. Register `iredox.tech` as an authorized
domain, with homepage `https://iredox.tech/ghaith`, privacy policy
`https://iredox.tech/ghaith/privacy`, and terms `https://iredox.tech/ghaith/terms`.

## Backend history

The `ghaith` Heroku app runs the backend at `https://ghaith-c77c2426ed4d.herokuapp.com`. Heroku Postgres Essential-0 is attached. The root `package.json` and `Procfile` use Heroku's native Node buildpack; the release command applies the schema. Database connections verify the RDS certificate using `backend/certs/rds-global-bundle.pem`.

The Android production endpoint targets the Heroku API. A debug APK was built and installed on the emulator. The GitHub chart workflow and its admin secret are configured, and a manual chart refresh succeeded. Automatic GitHub-to-Heroku deployment is not configured.

On 2026-11-10, release v19 deployed the admin/mobile integration changes from commit `e02cb9c` using a clean Git archive and the native Node buildpack. The release, API health endpoint, public mood endpoint, authenticated admin and its PostgreSQL/R2 configuration checks succeeded. A new debug APK was built at `androidApp/build/outputs/apk/debug/androidApp-debug.apk`; it has not been installed on a device or distributed as a release. The scheduled GitHub chart workflow was last observed completing successfully on 2026-11-09.

Later on 2026-11-10, release v21 deployed the listener and analytics fixes through commit `2d0996d`. Live health, overview, users, activity, playback, analytics and telemetry endpoints responded successfully. Analytics describes saved history rather than all listening sessions; retention and reciter-style breakdowns remain unavailable. A new debug APK includes the safer event queue and recording timestamps, but devices must install an updated app before those changes take effect.

Appwrite currently rejects document reads with `team_read_only`, so the cutover uses the existing Heroku catalog and bundled app data. Existing Appwrite accounts and private cloud documents are unavailable; users must create new accounts. Device-local data remains on the device, subject to the app's existing local storage behavior. Do not overwrite the existing Heroku catalog with demo fixtures.

If Appwrite access is restored later, an export can be performed with the existing migration script and a server key in the private, Git-ignored `backend/.env.heroku`. Accounts and private documents would still require an identity-preserving migration; importing documents alone does not migrate passwords or reconnect accounts.

On 2026-11-03, a read-only check found the app healthy, one Basic web dyno and one Essential-0 PostgreSQL database. Before cutover, the database contained 242 reciter records, one chart record, and no users, playlists, or play events. This is a snapshot, not proof that all catalog data has been migrated. Release v11 deployed the current backend and ran the database migration successfully. The required database, signing, admin, and Google configuration keys were present; their secret values were not displayed. A protected pre-cutover snapshot is stored in the ignored `backend/export` directory.
