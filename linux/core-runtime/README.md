# Native core runtime fixture

This crate is an internal, deliberately constrained native runtime acceptance step, not the actual Linux desktop client. It accepts no arbitrary executable, command, endpoint or configuration parameter. It refuses root and any network namespace other than loopback-only, and uses only the immutable official upstream binary mounted inside the isolated test container with its actual independently measured extracted SHA-256 pinned.

It uses the existing Rust desktop model to distinguish process startup, locally observable readiness, actual expected synthetic response, rejection of a malformed candidate, verified stop and listener closure, verified restart and actual owned-process exit. Signals are issued only against the unreaped direct owned child. No user/prod traffic is involved. The local fixture is not a generic proxy API and is never invoked by the public desktop prototype. RustCrypto sha2 performs binary verification and Nix supplies safe signal bindings. A production runtime will require separately validated executable custody, secret handling, configuration input, system integration and supported environments.

The native runner resolves only the locked dependencies, compiles on older standard Ubuntu 22.04 x64 and ARM64 images for Debian runtime compatibility, refuses execution outside a loopback-only namespace, and checks a same-size deliberately modified binary copy is rejected before it can execute. The positive test records actual readiness, verified local response, rejected candidate preserving the live child, observed graceful stop/reap and listener closure, stale-attempt rejection, restart and actual child exit resulting in the model's failed state. No production credential, remote destination, arbitrary user config, network policy, system service or release is accepted by this binary.

The fixture also has a one-response HTTP 503 negative control with the exact normal synthetic body. It requires a real observed origin response through the same verified owned child, demotes the model to ready but unverified with check failure, and rechecks successfully without launching a new child. The one-shot gate is always cleared before returning. This does not change any external network, proxy configuration or production behaviour.

Two typed fixed local-test profiles validate the target before retiring an existing owned child, and bind listener checks to the actual active profile. Selection settles idle; explicit start and verify launch a distinct attempt with its own fixed loopback listener. The native runtime acceptance checks old listener closure and the selected B's actual response. No arbitrary profile data or production custody change.

### Immutable installed direct-profile handoff (private candidate)

The installed-validation feature binds each selected synthetic direct profile to
its own anonymous Linux memory file. The only input is the existing canonical
typed direct-loopback value. The file must have exact private mode, exact bytes,
close-on-exec and write/grow/shrink/seal restrictions before either validation
or runtime spawn. The core reads the same parent-owned descriptor, not a fresh
mutable workspace pathname; selected installed profiles have no pathname
fallback. The prior complete saved-snapshot and generated private source file
checks remain to detect changed source material, and original process, listener,
identity and cleanup checks remain mandatory. Fixed malformed and fixed local
relay acceptance retain their separate existing paths. No kernel permission,
privilege escalation, external route, user credentials, generic config input,
installed default execution or public distribution is added.

The private native lifecycle acceptance explicitly checks real write, grow,
shrink and reseal refusal, mutable direct-profile pathname refusal, source drift
refusal before spawn, restored normal actual validation and startup, and closed
anonymous descriptors on session retirement. These are acceptance gates, not a
claim about arbitrary same-user adversaries or production configuration safety.

### Abrupt owner-loss containment (private candidate)

Every existing fixture-owned core spawn arms the ordinary Linux parent-death
signal in the child before exec and checks that its process parent has not
already changed. Abrupt owner loss uses SIGKILL; normal requested stop still
uses the existing graceful direct-child retirement. No arbitrary process/PID
interface, privilege increase, system service, production route or default
application execution is added. Linux parent-death semantics refer to the
spawning thread, and set-ID/capability transitions can clear the setting; the
fixed nonprivileged installed artifact and actual acceptance are the present
scope, not a universal process-supervision guarantee.

The isolated installed checker acts as a private child subreaper solely for a
crash case. It admits one exact owned held parent that starts and verifies its
own known local core; verifies the direct relationship, kills that parent via
its unreaped Child handle, and requires the kernel to kill the orphaned exact
core without a test signal. It reaps that adopted child, confirms both known
loopback ports free, and removes only its private crash workspace and receipt.
The intentional path does not claim automatic production disk recovery.

References: https://man7.org/linux/man-pages/man2/PR_SET_PDEATHSIG.2const.html
and https://man7.org/linux/man-pages/man2/PR_SET_CHILD_SUBREAPER.2const.html .
