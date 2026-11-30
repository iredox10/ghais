import type { FastifyInstance } from 'fastify';

const contact = 'iredoxtech@gmail.com';
const styles = `
:root{color-scheme:dark;--bg:#080d0c;--text:#f2f6f4;--muted:#b3c3bc;--line:#2c3c34;--accent:#66e3b0}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);font:17px/1.65 system-ui,sans-serif}
a{color:var(--accent);text-underline-offset:5px}a:hover{color:#fff}a:focus-visible{outline:2px solid var(--accent);outline-offset:6px}
.wrap{width:min(100% - 40px,1080px);margin:auto}header,footer{display:flex;align-items:center;justify-content:space-between;gap:24px;padding:28px 0}
header{border-bottom:1px solid var(--line)}.brand{display:flex;align-items:center;gap:12px;color:var(--text);text-decoration:none;font-weight:650;font-size:22px}
.brand svg{width:30px;height:38px}nav{display:flex;flex-wrap:wrap;gap:24px;font-size:15px}main{padding:80px 0 96px}h1,h2{line-height:1.12;letter-spacing:-.025em;text-wrap:balance}
h1{font-size:clamp(40px,7vw,80px);max-width:780px;margin:20px 0 28px;font-weight:600}h2{font-size:28px;margin:40px 0 16px}
p{max-width:66ch}.lead{font-size:21px;max-width:58ch;color:var(--muted)}.eyebrow{font-size:13px;letter-spacing:.12em;text-transform:uppercase;color:var(--accent)}
.actions{display:flex;align-items:center;flex-wrap:wrap;gap:24px;margin:32px 0 64px}.button{display:inline-block;background:var(--accent);color:var(--bg);padding:12px 22px;border-radius:8px;font-weight:600;text-decoration:none}.button:hover{background:#9af1cc;color:var(--bg)}
.features{display:grid;grid-template-columns:repeat(3,1fr);border-top:1px solid var(--line);gap:32px;padding-top:32px}.features h2{font-size:23px;margin:12px 0}.features p,footer,.muted{color:var(--muted)}
.number{font-size:13px;color:var(--accent)}.document{max-width:760px}.document h1{font-size:clamp(38px,6vw,56px)}.document h2{font-size:25px}.document p,.document li{color:#d1dcd6}.document li+li{margin-top:10px}footer{border-top:1px solid var(--line);font-size:14px}
.skip{position:absolute;left:16px;top:-100px;background:var(--bg);padding:10px}.skip:focus{top:8px}
@media(max-width:650px){header,footer{align-items:flex-start;flex-direction:column;gap:16px}nav{gap:18px}main{padding:48px 0 64px}.features{grid-template-columns:1fr;gap:20px}.actions{margin-bottom:44px}.lead{font-size:19px}}
`;

function page(title: string, description: string, content: string, document = false) {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>${title} · Ghaith</title><meta name="description" content="${description}"><link rel="stylesheet" href="/ghaith/styles.css"></head><body>
<a class="skip" href="#main">Skip to content</a><div class="wrap"><header><a class="brand" href="/ghaith" aria-label="Ghaith home">
<svg viewBox="0 0 60 80" fill="none" aria-hidden="true"><path d="M30 4S8 34 8 51a22 22 0 0044 0C52 34 30 4 30 4Z" stroke="#66e3b0" stroke-width="2"/><path d="M30 22S19 42 19 53c0 8 5 14 11 16-4-6-5-10-5-16 0-12 5-31 5-31Z" fill="#66e3b0"/></svg>Ghaith <span lang="ar" dir="rtl">غَيْث</span></a>
<nav aria-label="Main navigation"><a href="/ghaith">About the app</a><a href="/ghaith/privacy">Privacy</a><a href="mailto:${contact}">Contact</a></nav></header>
<main id="main"${document ? ' class="document"' : ''}>${content}</main><footer><span>Ghaith by Iredox</span><nav aria-label="Legal"><a href="/ghaith/privacy">Privacy policy</a><a href="/ghaith/terms">Terms of use</a></nav></footer></div></body></html>`;
}

const home = page('Quran listening, at your pace', 'Ghaith is an Android Quran listening app with reciters, playlists, offline downloads, and listening progress.', `
<span class="eyebrow">Quran listening for Android</span><h1>Make room for the Quran, every day.</h1>
<p class="lead">Ghaith brings reciters, surahs, and your listening progress together. Find a recitation, build a playlist, and return to where you left off.</p>
<div class="actions"><a class="button" href="mailto:${contact}?subject=Ghaith%20app%20access">Ask about app access</a><a href="/ghaith/privacy">How we use your data</a></div>
<section class="features" aria-label="App features"><div><span class="number">01 / LISTEN</span><h2>Your choice of recitation</h2><p>Browse reciters and surahs, save favourites, and create playlists for your day.</p></div>
<div><span class="number">02 / CONTINUE</span><h2>Keep your place</h2><p>Resume listening, follow your progress, and download audio for offline playback.</p></div>
<div><span class="number">03 / BUILD A HABIT</span><h2>A little, often</h2><p>Use listening reminders, routines, and memorisation tools to support your practice.</p></div></section>
<section><h2>An account that keeps things together</h2><p class="muted">Listen as a guest, or sign in to sync supported listening history, preferences, and saved items. Google sign-in uses your name, email address, and Google account identifier to create or find your Ghaith account. It does not request access to Gmail, contacts, or Google Drive.</p><p><a href="/ghaith/privacy">Read the privacy policy</a> or contact <a href="mailto:${contact}">${contact}</a>.</p></section>`);

const privacy = page('Privacy policy', 'How Ghaith handles account information, listening activity, device information, and your privacy requests.', `
<span class="eyebrow">Your information</span><h1>Privacy policy</h1><p class="muted">Updated 30 November 2026</p>
<p>This policy describes how Ghaith, operated by Iredox, handles information in the Quran listening app and on these public pages. Contact us at <a href="mailto:${contact}">${contact}</a> with privacy questions.</p>
<h2>Information the app handles</h2><ul>
<li><strong>Account information:</strong> your name, email address, account identifier, and sign-in credentials. Email/password accounts store a password hash rather than your plain-text password. The app stores session tokens on your device to keep you signed in.</li>
<li><strong>Google sign-in:</strong> Google provides an ID token. Our backend verifies it and uses your Google account identifier, email address, and name to create or link your Ghaith account. We do not request Gmail messages, contacts, or Google Drive files.</li>
<li><strong>Listening and saved activity:</strong> playback history and positions, listening time, reciter and surah activity, favourites, followed reciters, playlists, searches, reminders, routines, preferences, and memorisation progress. Supported information is stored locally and synced to our backend when connected.</li>
<li><strong>Guest activity:</strong> guest mode can send listening activity, app events, and device telemetry using a device-scoped guest identifier. Guest mode is not an analytics opt-out. Some local activity can be associated with your account when you sign in.</li>
<li><strong>Technical information:</strong> device identifiers, app/device details, app events, and connection information used to operate and troubleshoot the service. Our hosting and content providers can receive your IP address and request logs when your device connects.</li>
<li><strong>Optional features and support:</strong> microphone access is used for recording features when you grant permission. Support messages contain information you choose to send and may include app/device diagnostics shown in the message before sending.</li></ul>
<h2>How information is used</h2><p>We use this information to authenticate accounts, provide playback and downloads, sync saved activity, calculate listening statistics and charts, deliver reminders and app content, and diagnose errors. Google account data is used for account identification and sign-in; it is not used to request access to other Google services.</p>
<h2>Storage and service providers</h2><p>Account and synced app data are stored through our Heroku backend and PostgreSQL database. Cloudflare R2 provides hosted media storage. Google handles Google sign-in. Audio and other content may be delivered by external recitation and content providers, which receive the connection information needed to deliver those files. These providers process information under their own policies.</p><p>Administrators can access account, listening, and technical information to operate and support Ghaith. Network requests to our backend use HTTPS. No online service or device storage can be guaranteed completely secure.</p>
<h2>Retention and your choices</h2><p>Local app data remains on your device until you remove it or clear the app's storage. Server-side account and synced activity can remain after you sign out or uninstall; those actions do not delete the server records.</p><p>To request access, correction, or deletion of your account and associated data, email <a href="mailto:${contact}?subject=Ghaith%20privacy%20request">${contact}</a> from your account email address. For guest data, include the device/guest identifier if available. We may need to verify the request before acting. Backup copies and records needed for security or legal obligations may remain after deletion of active records.</p><p>You can revoke Ghaith's Google connection in your Google Account settings. Revoking that connection does not itself delete your Ghaith account. You can control microphone and notification permissions in your device settings.</p>
<h2>These public pages</h2><p>These pages do not set analytics cookies or load advertising trackers. The hosting service can still process ordinary connection logs to deliver and protect the website.</p>
<h2>Changes and contact</h2><p>We will update this page when our data practices change. For questions or requests, contact <a href="mailto:${contact}">${contact}</a>.</p>`, true);

const terms = page('Terms of use', 'Terms for using the Ghaith Quran listening app.', `
<span class="eyebrow">Using Ghaith</span><h1>Terms of use</h1><p class="muted">Updated 30 November 2026</p>
<p>Ghaith is a Quran listening app operated by Iredox. These terms describe use of the app and its services. For questions, contact <a href="mailto:${contact}">${contact}</a>.</p>
<h2>Accounts and responsible use</h2><p>Keep your sign-in credentials secure and provide accurate account information. Do not misuse the service, try to access another person's data, interfere with its operation, or redistribute material without permission from the relevant rights holder.</p>
<h2>Audio and app features</h2><p>Recitations and other content may be provided by third parties. Availability, download support, and features may change. The app's listening statistics, reminders, and memorisation tools are aids to your practice and can contain errors. Keep separate copies of information important to you.</p>
<h2>Privacy and account requests</h2><p>Our <a href="/ghaith/privacy">privacy policy</a> explains the account and activity information the app handles. Contact <a href="mailto:${contact}">${contact}</a> to ask about your account or request deletion.</p>
<h2>Availability and changes</h2><p>We work to maintain Ghaith, but do not promise uninterrupted playback, permanent availability of third-party content, or error-free operation. These terms do not limit rights that cannot be limited under applicable law. We will publish updates to these terms on this page.</p>`, true);

/** Public product and policy pages; independent of admin and mobile authentication. */
export async function publicSiteRoutes(app: FastifyInstance) {
  app.get('/', (_req, reply) => reply.redirect('/ghaith'));
  for (const [path, html] of [['/ghaith', home], ['/ghaith/', home], ['/ghaith/privacy', privacy], ['/ghaith/terms', terms]]) {
    app.get(path, (_req, reply) => reply
      .header('Content-Security-Policy', "default-src 'none'; style-src 'self'; img-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
      .header('X-Content-Type-Options', 'nosniff')
      .header('Referrer-Policy', 'strict-origin-when-cross-origin')
      .type('text/html; charset=utf-8').send(html));
  }
  app.get('/ghaith/styles.css', (_req, reply) => reply.type('text/css; charset=utf-8').send(styles));
}
