# Security policy

Postfly takes webhooks from the internet, keeps their secrets, and sends requests from inside
your network. A hole in it matters, and we thank you for reporting one.

## Reporting a vulnerability

Report it privately, and not in an issue, a pull request or a discussion. On GitHub, open the
**Security and quality** tab of this repository, click **Report a vulnerability**, and fill in
the form. [This link](https://github.com/postflyhq/postfly/security/advisories/new) opens it
straight away.

Say in the report:

- what is affected, and in which version of Postfly;
- how to make it happen, step by step or with a proof of concept;
- what someone who uses it gains.

Use secrets and data that you made up, and try it on a Postfly of your own.

## What happens then

The maintainers confirm that the report arrived, look into it, and work on a fix with you in a
private advisory. The fix comes out in a new release, together with the advisory, which credits
you unless you would rather not be named. Please keep the vulnerability to yourself until then.

## Supported versions

Until 1.0, a fix goes into a new release, and not into the older ones.
[Upgrade](docs/backup-and-upgrade.md#upgrade) says how to move to it.

## What counts

[Security](docs/security.md) says what Postfly protects and how. A way around it is a
vulnerability, such as:

- a webhook that a source stores although its signature is missing or wrong;
- a request to the web UI or the API that gets in without a sign-in, with a key that was
  revoked, or without the CSRF token;
- a secret, such as the secret of a source, the headers of a destination or an API key, in an
  answer after the one that set it, in the log, or unencrypted in the database;
- a delivery to an address that the settings of the destinations block;
- the body of a webhook that runs as a script in the web UI.

These are not:

- what the admin can do, such as reading every header of an event: hiding the values of some
  headers keeps them off the screen, and is no wall against the admin;
- what takes the encryption key, the database or the server to begin with;
- slowing Postfly down with a flood of requests, which a reverse proxy in front of it limits.
