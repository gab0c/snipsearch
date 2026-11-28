# SnipSearch

SnipSearch is a privacy-first Android digital assistant for selecting and searching on-screen content. It is designed for compatible Android phones, with GrapheneOS compatibility as a development priority.

See the [development guide](docs/development.md) to set up the GrapheneOS Pixel 7 Pro as the primary development and testing device, run the build checks, and use an emulator for supplemental coverage.

OCR uses bundled on-device models in the app process on bounded background workers. Screen content stays in RAM, and searches start only through explicit user actions, as described in the [security model](SECURITY.md#ocr-security-model) and [architecture plan](docs/plan.md).
