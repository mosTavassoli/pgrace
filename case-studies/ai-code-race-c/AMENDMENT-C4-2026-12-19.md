# Arm C fourth pre-collection amendment: sign in from the host browser

**19 December 2026 · Owner-approved · Astra review pending · No answers collected.**
This amendment changes only how the two subscription sign-ins reach the VM
described in [C3](AMENDMENT-C3-2026-12-18.md). The prompt, skeleton, models,
slot order, rubric, scoring, gate thresholds and every other C3 rule are
unchanged. It authorizes no collection or model request by itself.

## Why

C3 item 1 says the sign-ins are "made inside the VM". In practice the
collector account has no display, and the basic Hyper-V console cannot paste:
VMConnect **Type clipboard text** garbled a test string even with the guest
keyboard layout set to English (US) only (owner test, 19 December). A
confined graphical browser for the collector would be the largest and
riskiest remaining build, and would put the owner's passwords into the VM for
every one of the fresh per-slot sign-ins.

## What changes

1. **Browser outside the VM.** The owner opens each authorization page in
   the normal Windows browser. The owner's password and any second factor
   are entered only there. The OAuth client, its PKCE verifier and the
   resulting tokens stay inside the VM, in the collector's fresh slot, as C3
   requires.
2. **Mailbox instead of a clipboard.** During one online sign-in step,
   `vm/collector/signin.py` relays the login through a pseudo-terminal and
   runs a small HTTP page on the VM's Default Switch address. It accepts
   requests only from the Hyper-V host address (the default gateway) and
   only on a random 72-bit path token. It is served by a child process that
   drops to `nobody`. The page shows only the detected authorization link and
   a short status. It accepts one line of printable ASCII that is typed into
   the waiting prompt: the Claude code, or the browser address that OpenCode's
   ChatGPT sign-in asks for. Nothing crossing the mailbox is logged.
3. **Plain HTTP, disclosed.** The mailbox does not use TLS. Its traffic stays
   on the host's internal virtual switch. The values that cross it are an
   authorization URL (not secret) and a single-use authorization code or
   redirect. Both providers' flows use PKCE: the code is useless without
   the verifier, which never leaves the collector unit. Astra asked for
   confidential, authenticated transport. It noted that PKCE does not
   authenticate the page or protect the link's integrity. The only parties on
   that switch are the owner's own host and this VM, so an attacker able to
   alter the page would already control the host. The helper offers only links
   on the exact provider authorization origins (`claude.ai`/`claude.com`,
   `auth.openai.com`). The owner confirms the address bar and the provider's
   own consent screen before signing in. The page accepts one reply of the
   expected shape per step. **The owner chose plain HTTP on 19 December with
   this residual risk disclosed. Astra's objection stands and is recorded
   here.**
4. **No DNS for the collector.** For each online step the operator
   resolves a fixed list of names, the unit sees only a pinned `/etc/hosts`,
   and both the collector nftables phase and the unit's own IP filter allow
   only those exact IPv4 addresses on TCP 443, plus loopback to the one
   in-unit OpenCode server port. This is narrower than C3's "approved
   resolver and public TCP 443".

## Order

Offline: install the verified tools, then a dry run in a throwaway slot.
Online: one sign-in rehearsal per provider in throwaway slots, each proving
confinement inside the real online unit first. No model request is possible
from this helper. Subscription-only proof, request accounting and the
practice rows remain separate, later gates.
