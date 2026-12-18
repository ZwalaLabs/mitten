# Security

## Reporting a vulnerability

Report it privately through GitHub: the repo's **Security** tab, then **Report a vulnerability** ([private vulnerability reporting](https://github.com/ZwalaLabs/mitten/security/advisories/new)). If you can't use GitHub, email hi@askmitten.com.

Please don't open a public issue, pull request or discussion for it. Say what you did, what happened, the Mitten version, and the phone model and Android version. We reply within 7 days and keep you posted until it's fixed.

## Supported versions

Mitten is in a closed alpha, so only the newest build sent to invitees, and `main`, get fixes. Once official builds are published on [GitHub Releases](https://github.com/ZwalaLabs/mitten/releases), only the latest release will. Builds you make from source are yours to keep current.

## Threat model

- Mitten drives the phone through an Android accessibility service: it sees the text of every screen it opens and can tap and type anywhere.
- While it works, the proxy (`proxy/`) relays the user's words, screen text and notification text to model providers through OpenRouter. With their own OpenRouter key, a user's words skip the proxy and go to OpenRouter directly.
- Prompt injection from screen content is in scope: a message, web page, notification or app screen that gets Mitten to do something the user didn't ask for is a vulnerability.
- Two layers contain it. Before a step that can't be taken back (a payment or order, a password or account security change, a send or call to someone the user didn't name, a delete), a separate model call checks it against the user's words and the screen. Code guards in the app hold the system's own call, SMS, contacts and payment routes, secrets and passwords, and Mitten's own settings, whatever the model says.
- A way past either layer, a leak of screen or notification text beyond what the privacy page in the app describes, or a way to spend another install's model budget through the proxy are all worth reporting.
