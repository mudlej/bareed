# Bareed

Bareed is an open-source, self-hosted service for receiving reports from apps. Users choose what to send, and nothing is sent without their approval.

It has two parts:

- `server/`: a Cloudflare Worker with a D1 database that receives the reports and stores them.
- `android/`: a library for Android apps, the first client.

Crash reports work today. Other kinds of reports, such as user feedback, are planned.

The project is in early development and the documentation is still being written.

## License

Apache License 2.0. See [LICENSE](LICENSE).
