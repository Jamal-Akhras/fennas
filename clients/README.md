# Client libraries

Libraries for calling a Fennas gateway from your own code.

- `java` is the Java library. Its Maven coordinates are
  `io.github.jamal-akhras:fennas-client`, on Maven Central. It is a module
  of the root Maven build.
- `python` is the Python library. Install it from PyPI as `fennas`
  and import it as `fennas`.
- `typescript` is the TypeScript library. Install it from npm as
  `fennas`.
- `e2e` holds the harness that runs the Python and TypeScript libraries
  against a real gateway in CI (`serve.py` starts the server; each library
  keeps its own end-to-end tests next to its code).

The Python and npm packages are both named `fennas`. The Java artifact is
named `fennas-client`.

Each library wraps the vendor SDK you already use (OpenAI or Anthropic) and
points it at the gateway. See the README in each folder for how to use it, and
[CONTRIBUTING.md](../CONTRIBUTING.md) for how to run the checks.
