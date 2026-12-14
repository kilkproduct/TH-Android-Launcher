# The launcher's TH19 multiplayer protocol

Two copies of this engine can play each other over TCP. This document is the contract
between them.

**It is not the original game's networking.** *Unfinished Dream of All Living Ghost*
ships its own versus protocol; this engine neither speaks nor claims to speak it. A peer
that speaks a different version of *this* protocol is refused by name, and the refusal is
shown on screen rather than hidden in a log.

## Framing

Every frame is self-contained:

```
offset  size  field
     0     8  magic "THA19NET"
     8     2  protocol version (little-endian u16)   — currently 1
    10     1  message kind
    11     1  flags (reserved; must be 0)
    12     2  payload length (little-endian u16)     — at most 512
    14     n  payload
  14+n     4  CRC-32 (IEEE, the zlib polynomial) of bytes 8..14+n
```

The decoder never trusts a length: a frame is accepted only when the whole frame is
present, the CRC matches, the version matches, the flags are zero, and the payload parses
exactly. Leading noise is skipped one byte at a time until the magic reappears, so a
corrupted packet costs one message rather than the session. The receive buffer is capped,
so a peer that never sends a valid frame cannot grow it without bound.

All multi-byte integers are little-endian. Strings are length-prefixed UTF-8 and are
truncated by the encoder (error text to 120 characters) so a message can never exceed the
payload limit.

## Messages

| kind | name | payload | sent by |
|---|---|---|---|
| 1 | `Hello` | version, character key, card index, mode | both, at start |
| 2 | `Welcome` | seed (u64), player index, character key, card index | host |
| 3 | `Input` | frame (u64), button mask (u32) | both, every frame |
| 4 | `Checksum` | frame (u64), hash (u32) | both, every 60 frames |
| 5 | `Ready` | first frame (u64) | host |
| 6 | `Ping` | nonce (u32) | either |
| 7 | `Pong` | nonce (u32) | either |
| 8 | `ResyncRequest` | last confirmed frame (u64) | either |
| 9 | `ResyncState` | frame, hash, can-continue flag | either |
| 10 | `Desync` | frame, local hash, remote hash | either |
| 11 | `Bye` | reason code | either |
| 255 | `Error` | code, text | either |

Character keys are the engine's own (`"reimu"`, `"marisa"`, …). An unknown key is an
error, not a default: silently substituting a character would desync the match for a
reason nobody could see.

## Synchronisation

* Both peers simulate **both lanes** from the seed the host chose.
* Lane zero is always the host's character and lane one the guest's; both peers step lane
  zero first. The order is part of the protocol.
* Inputs travel up to `INPUT_DELAY = 3` frames ahead. A frame is simulated only once both
  inputs for it are known. A missing input **stalls** the simulation; it is never guessed.
* A stall longer than `STALL_LIMIT = 240` frames is treated as a disconnect.
* Every `CHECKSUM_INTERVAL = 60` frames each side sends a hash of both lanes. A mismatch
  stops the match with `Outcome::Desync { frame }`, and the result screen shows the frame
  and both hashes.

## Disconnect and reconnect

The peer keeps the last `REPLAY_WINDOW = 120` frames of inputs. On a dropped link the
session enters `Reconnecting` and the transport is asked to come back. When it does:

* if the peer's last confirmed frame is within the replay window, the match **continues**;
* otherwise both sides **restart** from the same seed and the same character picks, which
  is still the same fight from the same starting point — not a new one.

Either way, the decision is reported, not silent.

## What the protocol will not do

* It does not send the simulation state, so a restart is deterministic rather than a
  snapshot restore.
* It does not attempt to hide a desync by continuing anyway.
* It does not authenticate the peer beyond the version handshake. It is a same-network,
  two-phone feature: the launcher's network security model is the device's own, and the
  engine neither opens inbound ports unless started as a host nor accepts an address from
  anything but its own command line.

## Testing

`net.rs` carries the tests, all of them in-process or on loopback:

* round-trip of every message; corrupted CRC, wrong version, impossible length and
  truncation are each rejected with a distinct error;
* the decoder waits for the rest of a frame, resynchronises after noise, and survives a
  20 kB flood of garbage;
* two sessions run 240 frames of lockstep and stay in step;
* a checksum mismatch stops the match; a recorded mismatch is reported verbatim;
* a dropped link asks for a resync; a gap too long for the window restarts the match;
* a real TCP pair on loopback carries a frame from one `TcpLink` to another.
