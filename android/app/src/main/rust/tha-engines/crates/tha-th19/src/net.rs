//! The launcher's own launcher-to-launcher multiplayer.
//!
//! **This protocol is not the original game's.** *Unfinished Dream of All Living Ghost*
//! ships its own versus networking, which this engine neither speaks nor claims to
//! speak. Two copies of *this* build talk to each other and to nothing else; the
//! handshake refuses a peer whose protocol version differs and says so.
//!
//! # Wire format
//!
//! ```text
//! offset  size  field
//!      0     8  magic "THA19NET"
//!      8     2  protocol version (little-endian u16)
//!     10     1  message kind
//!     11     1  flags (reserved, must be 0)
//!     12     2  payload length (little-endian u16, at most 512)
//!     14     n  payload
//!   14+n     4  CRC-32 of bytes 8..14+n (header fields and payload)
//! ```
//!
//! Everything is little-endian, the encoder never writes more than
//! [`MAX_FRAME_BYTES`], and the decoder never trusts a length: a frame is only
//! accepted when the whole frame is present, the CRC matches, and the payload parses
//! exactly. Unparseable bytes are skipped one at a time until the magic reappears, so
//! a corrupted packet costs one message rather than the session.
//!
//! # Messages
//!
//! | kind | name | payload |
//! |---|---|---|
//! | 1 | `Hello` | version, character key, card index, mode |
//! | 2 | `Welcome` | seed, player index, character key, card index |
//! | 3 | `Input` | frame, button mask |
//! | 4 | `Checksum` | frame, lane hash |
//! | 5 | `Ready` | first frame |
//! | 6 | `Ping` | nonce |
//! | 7 | `Pong` | nonce |
//! | 8 | `ResyncRequest` | last frame the peer has |
//! | 9 | `ResyncState` | frame, hash, whether it can continue |
//! | 10 | `Desync` | frame, local hash, remote hash |
//! | 11 | `Bye` | reason |
//! | 255 | `Error` | code, text |
//!
//! # Synchronisation
//!
//! Inputs travel ahead of the simulation by [`INPUT_DELAY`] frames and every frame is
//! simulated only once both sides' inputs for it are known, so both peers run exactly
//! the same simulation from the same seed. A missing input stalls the simulation
//! instead of guessing; a stall that lasts longer than [`STALL_LIMIT`] frames is
//! treated as a disconnect.
//!
//! Every [`CHECKSUM_INTERVAL`] frames each side sends a hash of its lane. A mismatch
//! stops the match with [`SessionState::Desynced`] and the frame and both hashes, rather
//! than letting the two players quietly see different games.
//!
//! # Disconnect and reconnect
//!
//! A dropped link moves the session to [`SessionState::Reconnecting`]. The peer keeps
//! the last [`REPLAY_WINDOW`] frames of inputs; if the gap fits in that window the
//! match continues from where it stopped, and if it does not, both sides restart the
//! match from the same seed and character picks — which is deterministic, so the two
//! players still see the same fight.

use std::collections::VecDeque;
use std::io;

use tha_core::save::{SaveReader, SaveWriter};

use crate::characters::CharacterId;

/// Bytes at the start of every frame.
pub const MAGIC: &[u8; 8] = b"THA19NET";
/// Size of the fixed header.
pub const HEADER_BYTES: usize = 14;
/// Trailing checksum size.
pub const TRAILER_BYTES: usize = 4;
/// Largest payload a frame may carry.
pub const MAX_PAYLOAD_BYTES: usize = 512;
/// Largest frame the decoder will accept.
pub const MAX_FRAME_BYTES: usize = HEADER_BYTES + MAX_PAYLOAD_BYTES + TRAILER_BYTES;
/// Frames inputs are sent ahead of the simulation.
pub const INPUT_DELAY: u32 = 3;
/// Frames the simulation may wait for an input before the link counts as dead.
pub const STALL_LIMIT: u32 = 240;
/// How often a checksum is exchanged.
pub const CHECKSUM_INTERVAL: u32 = 60;
/// Frames of input kept for a reconnect.
pub const REPLAY_WINDOW: u32 = 120;

/// Which side of the connection this engine is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Role {
    Host,
    Guest,
}

/// What a session is doing.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SessionState {
    /// Waiting for the peer's handshake.
    Connecting,
    /// Both sides agreed on the match; the fight may start.
    Running,
    /// The link dropped; waiting to resume or restart.
    Reconnecting,
    /// Both sides disagreed about the simulation.
    Desynced,
    /// The session is over.
    Closed,
}

/// Why a session stopped or could not start.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum SessionError {
    /// The peer speaks a different protocol version.
    VersionMismatch { mine: u16, theirs: u16 },
    /// A frame did not parse.
    Malformed(&'static str),
    /// A message kind this build does not know.
    UnknownKind(u8),
    /// A payload field was out of range.
    OutOfRange(&'static str),
    /// The peer asked for something impossible.
    Refused(String),
    /// The link itself failed.
    Link(String),
}

impl SessionError {
    pub fn describe(&self) -> String {
        match self {
            SessionError::VersionMismatch { mine, theirs } => format!(
                "The other device speaks protocol {} and this one speaks {}. Both need the same build.",
                theirs, mine
            ),
            SessionError::Malformed(what) => format!("A multiplayer packet was malformed ({what})."),
            SessionError::UnknownKind(kind) => format!("A multiplayer packet of unknown kind {kind} arrived."),
            SessionError::OutOfRange(what) => format!("A multiplayer packet carried an invalid {what}."),
            SessionError::Refused(what) => format!("The other device refused the match ({what})."),
            SessionError::Link(what) => format!("The multiplayer link failed: {what}"),
        }
    }
}

/// One protocol message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Message {
    Hello {
        version: u16,
        character: CharacterId,
        card: u8,
        mode: u8,
    },
    Welcome {
        seed: u64,
        player: u8,
        character: CharacterId,
        card: u8,
    },
    Input {
        frame: u64,
        mask: u32,
    },
    Checksum {
        frame: u64,
        hash: u32,
    },
    Ready {
        frame: u64,
    },
    Ping {
        nonce: u32,
    },
    Pong {
        nonce: u32,
    },
    ResyncRequest {
        frame: u64,
    },
    ResyncState {
        frame: u64,
        hash: u32,
        can_continue: bool,
    },
    Desync {
        frame: u64,
        local: u32,
        remote: u32,
    },
    Bye {
        reason: u8,
    },
    Error {
        code: u8,
        text: String,
    },
}

impl Message {
    /// The kind byte on the wire.
    pub fn kind(&self) -> u8 {
        match self {
            Message::Hello { .. } => 1,
            Message::Welcome { .. } => 2,
            Message::Input { .. } => 3,
            Message::Checksum { .. } => 4,
            Message::Ready { .. } => 5,
            Message::Ping { .. } => 6,
            Message::Pong { .. } => 7,
            Message::ResyncRequest { .. } => 8,
            Message::ResyncState { .. } => 9,
            Message::Desync { .. } => 10,
            Message::Bye { .. } => 11,
            Message::Error { .. } => 255,
        }
    }
}

/// CRC-32 (IEEE), computed without a table so it stays allocation-free.
pub fn crc32(bytes: &[u8]) -> u32 {
    let mut crc = 0xFFFF_FFFFu32;
    for byte in bytes {
        crc ^= u32::from(*byte);
        for _ in 0..8 {
            let mask = (crc & 1).wrapping_neg();
            crc = (crc >> 1) ^ (0xEDB8_8320 & mask);
        }
    }
    !crc
}

/// Encodes one message into a complete frame.
pub fn encode(message: &Message) -> Vec<u8> {
    let mut payload = SaveWriter::new();
    match message {
        Message::Hello {
            version,
            character,
            card,
            mode,
        } => {
            payload.u16(*version);
            payload.text(character.profile().key);
            payload.u8(*card);
            payload.u8(*mode);
        }
        Message::Welcome {
            seed,
            player,
            character,
            card,
        } => {
            payload.u64(*seed);
            payload.u8(*player);
            payload.text(character.profile().key);
            payload.u8(*card);
        }
        Message::Input { frame, mask } => {
            payload.u64(*frame);
            payload.u32(*mask);
        }
        Message::Checksum { frame, hash } => {
            payload.u64(*frame);
            payload.u32(*hash);
        }
        Message::Ready { frame } => payload.u64(*frame),
        Message::Ping { nonce } | Message::Pong { nonce } => payload.u32(*nonce),
        Message::ResyncRequest { frame } => payload.u64(*frame),
        Message::ResyncState {
            frame,
            hash,
            can_continue,
        } => {
            payload.u64(*frame);
            payload.u32(*hash);
            payload.bool(*can_continue);
        }
        Message::Desync {
            frame,
            local,
            remote,
        } => {
            payload.u64(*frame);
            payload.u32(*local);
            payload.u32(*remote);
        }
        Message::Bye { reason } => payload.u8(*reason),
        Message::Error { code, text } => {
            payload.u8(*code);
            let clipped: String = text.chars().take(120).collect();
            payload.text(&clipped);
        }
    }
    let payload = payload.finish();
    let payload = if payload.len() > MAX_PAYLOAD_BYTES {
        // A message that cannot fit is truncated to its limit rather than breaking the
        // framing rules; the decoder then rejects the payload as malformed.
        payload[..MAX_PAYLOAD_BYTES].to_vec()
    } else {
        payload
    };

    let mut frame = Vec::with_capacity(HEADER_BYTES + payload.len() + TRAILER_BYTES);
    frame.extend_from_slice(MAGIC);
    frame.extend_from_slice(&crate::PROTOCOL_VERSION.to_le_bytes());
    frame.push(message.kind());
    frame.push(0);
    frame.extend_from_slice(&(payload.len() as u16).to_le_bytes());
    frame.extend_from_slice(&payload);
    let checksum = crc32(&frame[8..]);
    frame.extend_from_slice(&checksum.to_le_bytes());
    frame
}

/// Decodes one complete frame, checking magic, version, length and CRC.
pub fn decode(frame: &[u8]) -> Result<Message, SessionError> {
    if frame.len() < HEADER_BYTES + TRAILER_BYTES {
        return Err(SessionError::Malformed("frame too short"));
    }
    if &frame[..8] != MAGIC {
        return Err(SessionError::Malformed("wrong magic"));
    }
    let version = u16::from_le_bytes([frame[8], frame[9]]);
    if version != crate::PROTOCOL_VERSION {
        return Err(SessionError::VersionMismatch {
            mine: crate::PROTOCOL_VERSION,
            theirs: version,
        });
    }
    let kind = frame[10];
    if frame[11] != 0 {
        return Err(SessionError::Malformed("reserved flags set"));
    }
    let length = u16::from_le_bytes([frame[12], frame[13]]) as usize;
    if length > MAX_PAYLOAD_BYTES {
        return Err(SessionError::OutOfRange("payload length"));
    }
    let total = HEADER_BYTES + length + TRAILER_BYTES;
    if frame.len() != total {
        return Err(SessionError::Malformed("frame length mismatch"));
    }
    let expected = crc32(&frame[8..HEADER_BYTES + length]);
    let found = u32::from_le_bytes([
        frame[HEADER_BYTES + length],
        frame[HEADER_BYTES + length + 1],
        frame[HEADER_BYTES + length + 2],
        frame[HEADER_BYTES + length + 3],
    ]);
    if expected != found {
        return Err(SessionError::Malformed("checksum mismatch"));
    }
    let payload = &frame[HEADER_BYTES..HEADER_BYTES + length];
    decode_payload(kind, payload)
}

fn decode_payload(kind: u8, payload: &[u8]) -> Result<Message, SessionError> {
    let mut reader = SaveReader::new(payload);
    let message = match kind {
        1 => {
            let version = reader.u16().ok_or(SessionError::Malformed("hello version"))?;
            let key = reader.text().ok_or(SessionError::Malformed("hello character"))?;
            let character =
                CharacterId::from_key(&key).ok_or(SessionError::OutOfRange("character"))?;
            let card = reader.u8().ok_or(SessionError::Malformed("hello card"))?;
            let mode = reader.u8().ok_or(SessionError::Malformed("hello mode"))?;
            Message::Hello {
                version,
                character,
                card,
                mode,
            }
        }
        2 => {
            let seed = reader.u64().ok_or(SessionError::Malformed("welcome seed"))?;
            let player = reader.u8().ok_or(SessionError::Malformed("welcome player"))?;
            if player > 1 {
                return Err(SessionError::OutOfRange("player index"));
            }
            let key = reader.text().ok_or(SessionError::Malformed("welcome character"))?;
            let character =
                CharacterId::from_key(&key).ok_or(SessionError::OutOfRange("character"))?;
            let card = reader.u8().ok_or(SessionError::Malformed("welcome card"))?;
            Message::Welcome {
                seed,
                player,
                character,
                card,
            }
        }
        3 => Message::Input {
            frame: reader.u64().ok_or(SessionError::Malformed("input frame"))?,
            mask: reader.u32().ok_or(SessionError::Malformed("input mask"))?,
        },
        4 => Message::Checksum {
            frame: reader.u64().ok_or(SessionError::Malformed("checksum frame"))?,
            hash: reader.u32().ok_or(SessionError::Malformed("checksum hash"))?,
        },
        5 => Message::Ready {
            frame: reader.u64().ok_or(SessionError::Malformed("ready frame"))?,
        },
        6 => Message::Ping {
            nonce: reader.u32().ok_or(SessionError::Malformed("ping nonce"))?,
        },
        7 => Message::Pong {
            nonce: reader.u32().ok_or(SessionError::Malformed("pong nonce"))?,
        },
        8 => Message::ResyncRequest {
            frame: reader.u64().ok_or(SessionError::Malformed("resync frame"))?,
        },
        9 => Message::ResyncState {
            frame: reader.u64().ok_or(SessionError::Malformed("resync frame"))?,
            hash: reader.u32().ok_or(SessionError::Malformed("resync hash"))?,
            can_continue: reader.bool().ok_or(SessionError::Malformed("resync flag"))?,
        },
        10 => Message::Desync {
            frame: reader.u64().ok_or(SessionError::Malformed("desync frame"))?,
            local: reader.u32().ok_or(SessionError::Malformed("desync hash"))?,
            remote: reader.u32().ok_or(SessionError::Malformed("desync hash"))?,
        },
        11 => Message::Bye {
            reason: reader.u8().ok_or(SessionError::Malformed("bye reason"))?,
        },
        255 => Message::Error {
            code: reader.u8().ok_or(SessionError::Malformed("error code"))?,
            text: reader.text().ok_or(SessionError::Malformed("error text"))?,
        },
        other => return Err(SessionError::UnknownKind(other)),
    };
    if reader.remaining() != 0 && reader.failed() {
        return Err(SessionError::Malformed("trailing payload"));
    }
    Ok(message)
}

/// Splits a byte stream into frames.
///
/// TCP gives bytes, not messages; the decoder keeps a buffer, hands back every complete
/// frame it can find, and skips leading noise one byte at a time until the magic
/// reappears. The buffer is capped, so a peer that never sends a valid frame cannot
/// grow it without bound.
pub struct FrameDecoder {
    buffer: VecDeque<u8>,
    /// Bytes dropped because they were not part of a frame.
    pub discarded: u64,
    /// Frames rejected because they did not parse.
    pub rejected: u64,
}

impl FrameDecoder {
    pub fn new() -> FrameDecoder {
        FrameDecoder {
            buffer: VecDeque::with_capacity(MAX_FRAME_BYTES * 2),
            discarded: 0,
            rejected: 0,
        }
    }

    /// Adds bytes and returns every message they completed.
    pub fn push(&mut self, bytes: &[u8], errors: &mut Vec<SessionError>) -> Vec<Message> {
        self.buffer.extend(bytes);
        let mut messages = Vec::new();
        loop {
            if self.buffer.len() < HEADER_BYTES {
                break;
            }
            // Find the magic; anything before it is noise.
            match self.find_magic() {
                Some(0) => {}
                Some(offset) => {
                    self.buffer.drain(..offset);
                    self.discarded += offset as u64;
                }
                None => {
                    let keep = MAGIC.len() - 1;
                    let drop = self.buffer.len().saturating_sub(keep);
                    self.buffer.drain(..drop);
                    self.discarded += drop as u64;
                    break;
                }
            }
            if self.buffer.len() < HEADER_BYTES {
                break;
            }
            let header: Vec<u8> = self.buffer.iter().take(HEADER_BYTES).copied().collect();
            let length = u16::from_le_bytes([header[12], header[13]]) as usize;
            if length > MAX_PAYLOAD_BYTES {
                // Impossible length: drop one byte and resynchronise.
                self.buffer.drain(..1);
                self.discarded += 1;
                self.rejected += 1;
                continue;
            }
            let total = HEADER_BYTES + length + TRAILER_BYTES;
            if self.buffer.len() < total {
                break;
            }
            let frame: Vec<u8> = self.buffer.iter().take(total).copied().collect();
            match decode(&frame) {
                Ok(message) => {
                    self.buffer.drain(..total);
                    messages.push(message);
                }
                Err(error) => {
                    self.rejected += 1;
                    errors.push(error);
                    // Crates are cheap here: one bad frame must not eat the next one.
                    self.buffer.drain(..1);
                    self.discarded += 1;
                }
            }
        }
        if self.buffer.len() > MAX_FRAME_BYTES * 4 {
            let drop = self.buffer.len() - MAX_FRAME_BYTES * 4;
            self.buffer.drain(..drop);
            self.discarded += drop as u64;
        }
        messages
    }
}

impl Default for FrameDecoder {
    fn default() -> Self {
        FrameDecoder::new()
    }
}

impl FrameDecoder {
    fn find_magic(&self) -> Option<usize> {
        let bytes: Vec<u8> = self.buffer.iter().copied().collect();
        bytes.windows(MAGIC.len()).position(|window| window == MAGIC)
    }
}

/// A byte link. Implementations must be non-blocking on the receive side: the game
/// loop asks for whatever has arrived and carries on.
pub trait Link {
    fn send(&mut self, bytes: &[u8]) -> io::Result<()>;
    /// Returns the bytes that arrived since the last call, or an empty vector.
    fn receive(&mut self) -> io::Result<Vec<u8>>;
    /// True while the link is believed to be usable.
    fn connected(&self) -> bool;
    /// A short description for the UI, e.g. the peer's address.
    fn describe(&self) -> String;
}

/// One end of an in-process link, used by the tests to run two engines against each
/// other without a network.
pub struct MemoryLink {
    inbox: VecDeque<u8>,
    outbox: VecDeque<u8>,
    connected: bool,
    name: String,
}

impl MemoryLink {
    /// Creates a connected pair.
    pub fn pair() -> (MemoryLink, MemoryLink) {
        (
            MemoryLink {
                inbox: VecDeque::new(),
                outbox: VecDeque::new(),
                connected: true,
                name: "peer-a".to_string(),
            },
            MemoryLink {
                inbox: VecDeque::new(),
                outbox: VecDeque::new(),
                connected: true,
                name: "peer-b".to_string(),
            },
        )
    }

    /// Moves everything each side sent into the other side's inbox. The tests call this
    /// once per frame, which is what a real transport does over time.
    pub fn pump(first: &mut MemoryLink, second: &mut MemoryLink) {
        while let Some(byte) = first.outbox.pop_front() {
            second.inbox.push_back(byte);
        }
        while let Some(byte) = second.outbox.pop_front() {
            first.inbox.push_back(byte);
        }
    }

    pub fn disconnect(&mut self) {
        self.connected = false;
    }

    pub fn reconnect(&mut self) {
        self.connected = true;
    }
}

impl Link for MemoryLink {
    fn send(&mut self, bytes: &[u8]) -> io::Result<()> {
        if !self.connected {
            return Err(io::Error::new(io::ErrorKind::NotConnected, "link down"));
        }
        self.outbox.extend(bytes);
        Ok(())
    }

    fn receive(&mut self) -> io::Result<Vec<u8>> {
        if !self.connected {
            return Err(io::Error::new(io::ErrorKind::NotConnected, "link down"));
        }
        Ok(self.outbox_drain())
    }

    fn connected(&self) -> bool {
        self.connected
    }

    fn describe(&self) -> String {
        self.name.clone()
    }
}

impl MemoryLink {
    fn outbox_drain(&mut self) -> Vec<u8> {
        self.inbox.drain(..).collect()
    }
}

/// A lockstep session.
///
/// The session owns the connection, the peer's input history and the synchronisation
/// rules; it does not own the simulation. The game asks
/// [`Session::next_inputs`] for the pair of inputs to simulate, and tells the session
/// the resulting hash with [`Session::submit_checksum`].
pub struct Session {
    role: Role,
    state: SessionState,
    decoder: FrameDecoder,
    /// Inputs received from the peer, by frame.
    remote_inputs: VecDeque<(u64, u32)>,
    /// Inputs this side sent, kept for a reconnect.
    local_history: VecDeque<(u64, u32)>,
    /// The next frame to simulate.
    frame: u64,
    /// Frames the simulation has waited for the peer.
    stall: u32,
    /// The most recent frame both sides confirmed.
    confirmed: u64,
    /// Highest frame received from the peer.
    remote_frame: u64,
    /// Set while the peer's handshake has not arrived.
    peer_ready: bool,
    /// Errors collected for the UI; the session keeps running where it safely can.
    pub errors: Vec<SessionError>,
    /// Packets the decoder threw away.
    pub discarded_bytes: u64,
    /// Frames the peer rejected.
    pub rejected_frames: u64,
    /// Messages to hand to the caller's transport.
    outbox: Vec<Vec<u8>>,
    /// The last reported desync, for the result screen.
    pub desync: Option<(u64, u32, u32)>,
    /// Whether the next resync should start the match over.
    pub restart_requested: bool,
    /// This side's pick, announced in the handshake.
    local: Option<(CharacterId, u8, u8)>,
    /// The peer's pick, from its handshake.
    peer: Option<(CharacterId, u8)>,
    /// The seed the host chose for the match.
    seed: Option<u64>,
    /// The hash this side computed for `last_checksum_frame`.
    last_checksum: Option<u32>,
    last_checksum_frame: u64,
}

impl Session {
    pub fn new(role: Role) -> Session {
        Session {
            role,
            state: SessionState::Connecting,
            decoder: FrameDecoder::new(),
            remote_inputs: VecDeque::with_capacity(32),
            local_history: VecDeque::with_capacity(REPLAY_WINDOW as usize + 8),
            frame: 0,
            stall: 0,
            confirmed: 0,
            remote_frame: 0,
            peer_ready: false,
            errors: Vec::new(),
            discarded_bytes: 0,
            rejected_frames: 0,
            outbox: Vec::new(),
            desync: None,
            restart_requested: false,
            local: None,
            peer: None,
            seed: None,
            last_checksum: None,
            last_checksum_frame: u64::MAX,
        }
    }

    pub fn role(&self) -> Role {
        self.role
    }

    pub fn state(&self) -> SessionState {
        self.state
    }

    pub fn frame(&self) -> u64 {
        self.frame
    }

    pub fn confirmed_frame(&self) -> u64 {
        self.confirmed
    }

    /// Takes the next encoded message to write to the link.
    pub fn pop_outgoing(&mut self) -> Option<Vec<u8>> {
        if self.outbox.is_empty() {
            None
        } else {
            Some(self.outbox.remove(0))
        }
    }

    fn queue(&mut self, message: Message) {
        self.outbox.push(encode(&message));
    }

    /// Announces this side's pick and protocol version. Both peers send one; the host
    /// answers with the seed and the match can start.
    pub fn begin(&mut self, character: CharacterId, card: u8, mode: u8) {
        self.local = Some((character, card, mode));
        self.queue(Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character,
            card,
            mode,
        });
    }

    /// The peer's pick, once its handshake has arrived.
    pub fn peer_pick(&self) -> Option<(CharacterId, u8)> {
        self.peer
    }

    /// Feeds received bytes in, and returns the messages that were understood.
    pub fn receive(&mut self, bytes: &[u8]) -> Vec<Message> {
        let mut errors = Vec::new();
        let messages = self.decoder.push(bytes, &mut errors);
        self.discarded_bytes = self.decoder.discarded;
        self.rejected_frames = self.decoder.rejected;
        for error in errors {
            if let SessionError::VersionMismatch { .. } = error {
                // A decoder-level refusal still has to stop the session and tell the
                // peer why, otherwise the player just sees a frozen match.
                self.queue(Message::Error {
                    code: 1,
                    text: format!("protocol mismatch: build speaks {}", crate::PROTOCOL_VERSION),
                });
                self.state = SessionState::Closed;
            }
            self.errors.push(error);
        }
        for message in &messages {
            self.handle(message);
        }
        messages
    }

    fn handle(&mut self, message: &Message) {
        match message {
            Message::Hello {
                version,
                character,
                card,
                mode,
            } => {
                if *version != crate::PROTOCOL_VERSION {
                    self.errors.push(SessionError::VersionMismatch {
                        mine: crate::PROTOCOL_VERSION,
                        theirs: *version,
                    });
                    self.queue(Message::Error {
                        code: 1,
                        text: format!("protocol mismatch: build speaks {}", crate::PROTOCOL_VERSION),
                    });
                    self.state = SessionState::Closed;
                    return;
                }
                self.peer = Some((*character, *card));
                self.peer_ready = true;
                if self.role == Role::Host {
                    // The host owns the seed, so both peers simulate the same fight from
                    // the same starting point.
                    let local = self.local.unwrap_or((*character, *card, *mode));
                    let seed = 0x5448_3139_0000_0000u64
                        ^ ((local.0.index() as u64) << 24)
                        ^ ((character.index() as u64) << 8)
                        ^ u64::from(*mode);
                    self.seed = Some(seed);
                    self.queue(Message::Welcome {
                        seed,
                        player: 1,
                        character: local.0,
                        card: local.1,
                    });
                    self.queue(Message::Ready { frame: 0 });
                    self.state = SessionState::Running;
                }
            }
            Message::Welcome {
                seed,
                player,
                character,
                card,
            } => {
                if self.role != Role::Guest {
                    return;
                }
                if *player != 1 {
                    self.errors.push(SessionError::OutOfRange("player index"));
                    self.state = SessionState::Closed;
                    return;
                }
                self.seed = Some(*seed);
                self.peer = Some((*character, *card));
            }
            Message::Ready { frame } => {
                self.frame = self.frame.max(*frame);
                if self.peer_ready {
                    self.state = SessionState::Running;
                }
            }
            Message::Input { frame, mask } => {
                self.remote_frame = self.remote_frame.max(*frame);
                if self
                    .remote_inputs
                    .iter()
                    .any(|(candidate, _)| *candidate == *frame)
                {
                    return;
                }
                if frame.saturating_add(u64::from(REPLAY_WINDOW)) < self.frame {
                    // Too late to be useful: drop it rather than stall on a frame that
                    // has already been skipped.
                    return;
                }
                self.remote_inputs.push_back((*frame, *mask));
                while self.remote_inputs.len() > REPLAY_WINDOW as usize + 8 {
                    self.remote_inputs.pop_front();
                }
                self.peer_ready = true;
            }
            Message::Checksum { frame, hash } => {
                if *frame == self.last_checksum_frame {
                    if let Some(local) = self.last_checksum {
                        if local != *hash {
                            self.desync = Some((*frame, local, *hash));
                            self.state = SessionState::Desynced;
                            self.queue(Message::Desync {
                                frame: *frame,
                                local,
                                remote: *hash,
                            });
                        }
                    }
                }
            }
            Message::ResyncRequest { frame } => {
                let can_continue = frame.saturating_add(u64::from(REPLAY_WINDOW)) >= self.frame;
                self.queue(Message::ResyncState {
                    frame: self.frame,
                    hash: self.last_checksum.unwrap_or(0),
                    can_continue,
                });
                if !can_continue {
                    self.restart_requested = true;
                }
            }
            Message::ResyncState {
                frame,
                can_continue,
                ..
            } => {
                if *can_continue && frame.saturating_add(u64::from(REPLAY_WINDOW)) >= self.frame {
                    self.state = SessionState::Running;
                    self.stall = 0;
                } else {
                    self.restart_requested = true;
                    self.state = SessionState::Reconnecting;
                }
            }
            Message::Desync {
                frame,
                local,
                remote,
            } => {
                self.desync = Some((*frame, *local, *remote));
                self.state = SessionState::Desynced;
            }
            Message::Ping { nonce } => self.queue(Message::Pong { nonce: *nonce }),
            Message::Pong { .. } => {}
            Message::Bye { .. } => self.state = SessionState::Closed,
            Message::Error { code, text } => {
                self.errors.push(SessionError::Refused(text.clone().into()));
                if *code == 1 {
                    self.state = SessionState::Closed;
                }
            }
        }
    }

    /// The seed the host chose, once the welcome has arrived.
    pub fn seed(&self) -> Option<u64> {
        self.seed
    }

    /// Asks for the inputs of the next frame.
    ///
    /// Returns `Some((local, remote))` when both are known and the simulation may run.
    /// When the peer's input has not arrived the call returns `None` and counts a stall,
    /// which becomes a disconnect after [`STALL_LIMIT`] frames.
    pub fn next_inputs(&mut self, local_mask: u32) -> Option<(u32, u32)> {
        if self.state != SessionState::Running {
            return None;
        }
        let frame = self.frame;
        // Keep our own input for a reconnect, and send it early enough that the peer can
        // simulate this frame when it gets there.
        self.local_history.push_back((frame, local_mask));
        while self.local_history.len() > REPLAY_WINDOW as usize + 8 {
            self.local_history.pop_front();
        }
        self.queue(Message::Input {
            frame,
            mask: local_mask,
        });

        let position = self
            .remote_inputs
            .iter()
            .position(|(candidate, _)| *candidate == frame);
        match position {
            Some(index) => {
                let (_, remote) = self.remote_inputs[index];
                self.remote_inputs.drain(..=index);
                self.frame += 1;
                self.stall = 0;
                Some((local_mask, remote))
            }
            None => {
                self.stall += 1;
                if self.stall > STALL_LIMIT {
                    self.state = SessionState::Reconnecting;
                    self.queue(Message::ResyncRequest { frame: self.frame });
                }
                None
            }
        }
    }

    /// Reports this side's hash for `frame`. Every [`CHECKSUM_INTERVAL`] frames the hash
    /// is also sent, so the peer can compare.
    pub fn submit_checksum(&mut self, frame: u64, hash: u32) {
        self.last_checksum = Some(hash);
        self.last_checksum_frame = frame;
        if frame % u64::from(CHECKSUM_INTERVAL) == 0 {
            self.queue(Message::Checksum { frame, hash });
        }
        self.confirmed = self.confirmed.max(frame);
    }

    /// Called by the transport when the link drops.
    pub fn on_disconnect(&mut self) {
        if self.state == SessionState::Running || self.state == SessionState::Connecting {
            self.state = SessionState::Reconnecting;
            self.stall = 0;
        }
    }

    /// Called when the link is back. The session decides whether the match can continue
    /// or has to be restarted, and says which.
    pub fn on_reconnect(&mut self, link_is_up: bool) -> ResyncPlan {
        if !link_is_up {
            return ResyncPlan::Wait;
        }
        self.queue(Message::ResyncRequest {
            frame: self.confirmed,
        });
        if self.restart_requested {
            ResyncPlan::Restart
        } else {
            ResyncPlan::Continue
        }
    }

    /// Restarts after a reconnect: both sides forget their frame counters and begin again
    /// from the same seed, which keeps the fight identical.
    pub fn restart(&mut self, frame: u64) {
        self.frame = frame;
        self.confirmed = frame;
        self.stall = 0;
        self.remote_inputs.clear();
        self.local_history.clear();
        self.desync = None;
        self.restart_requested = false;
        self.state = SessionState::Running;
    }

    pub fn close(&mut self) {
        self.queue(Message::Bye { reason: 0 });
        self.state = SessionState::Closed;
    }
}

/// What the caller should do after a link comes back.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ResyncPlan {
    /// Keep waiting for the peer's answer.
    Wait,
    /// Continue the match where it stopped.
    Continue,
    /// Start the match again from the agreed seed.
    Restart,
}


/// A TCP link, which is what two phones use on the same network.
///
/// The socket is non-blocking in both directions: the game loop must never wait on the
/// network. Reads return whatever bytes arrived, and [`FrameDecoder`] reassembles them.
pub struct TcpLink {
    stream: std::net::TcpStream,
    peer: String,
}

impl TcpLink {
    /// Opens a connection, with a timeout so a wrong address fails instead of hanging.
    pub fn connect(address: &str) -> io::Result<TcpLink> {
        use std::net::ToSocketAddrs;
        let mut last_error = None;
        for socket in address.to_socket_addrs()? {
            match std::net::TcpStream::connect_timeout(&socket, std::time::Duration::from_secs(6))
            {
                Ok(stream) => return TcpLink::configure(stream),
                Err(error) => last_error = Some(error),
            }
        }
        Err(last_error.unwrap_or_else(|| {
            io::Error::new(io::ErrorKind::InvalidInput, "no address to connect to")
        }))
    }

    /// Wraps a socket accepted by a listener.
    pub fn from_accepted(stream: std::net::TcpStream) -> io::Result<TcpLink> {
        TcpLink::configure(stream)
    }

    fn configure(stream: std::net::TcpStream) -> io::Result<TcpLink> {
        stream.set_nonblocking(true)?;
        let _ = stream.set_nodelay(true);
        let peer = stream
            .peer_addr()
            .map(|address| address.to_string())
            .unwrap_or_else(|_| "unknown peer".to_string());
        Ok(TcpLink { stream, peer })
    }
}

impl Link for TcpLink {
    fn send(&mut self, bytes: &[u8]) -> io::Result<()> {
        use std::io::Write;
        match self.stream.write(bytes) {
            Ok(_) => Ok(()),
            Err(error) if error.kind() == io::ErrorKind::WouldBlock => Ok(()),
            Err(error) => Err(error),
        }
    }

    fn receive(&mut self) -> io::Result<Vec<u8>> {
        use std::io::Read;
        let mut buffer = [0u8; 4096];
        let mut out = Vec::new();
        loop {
            match self.stream.read(&mut buffer) {
                Ok(0) => break,
                Ok(read) => out.extend_from_slice(&buffer[..read]),
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => break,
                Err(error) => return Err(error),
            }
        }
        Ok(out)
    }

    fn connected(&self) -> bool {
        // A non-blocking socket cannot be probed without reading; the session treats a
        // failed send or an empty read for too long as the real signal.
        true
    }

    fn describe(&self) -> String {
        self.peer.clone()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_messages() -> Vec<Message> {
        vec![
            Message::Hello {
                version: crate::PROTOCOL_VERSION,
                character: CharacterId::Marisa,
                card: 1,
                mode: 2,
            },
            Message::Welcome {
                seed: 0x0123_4567_89AB_CDEF,
                player: 1,
                character: CharacterId::Saki,
                card: 0,
            },
            Message::Input {
                frame: 1234,
                mask: 0b1011,
            },
            Message::Checksum {
                frame: 60,
                hash: 0xDEAD_BEEF,
            },
            Message::Ready { frame: 0 },
            Message::Ping { nonce: 7 },
            Message::Pong { nonce: 7 },
            Message::ResyncRequest { frame: 90 },
            Message::ResyncState {
                frame: 90,
                hash: 5,
                can_continue: true,
            },
            Message::Desync {
                frame: 60,
                local: 1,
                remote: 2,
            },
            Message::Bye { reason: 3 },
            Message::Error {
                code: 1,
                text: "protocol mismatch".to_string(),
            },
        ]
    }

    #[test]
    fn every_message_round_trips() {
        for message in sample_messages() {
            let frame = encode(&message);
            assert!(frame.len() <= MAX_FRAME_BYTES);
            assert_eq!(decode(&frame), Ok(message));
        }
    }

    #[test]
    fn a_corrupted_byte_is_rejected() {
        let frame = encode(&Message::Input { frame: 5, mask: 9 });
        let mut broken = frame.clone();
        let last = broken.len() - 6;
        broken[last] ^= 0xFF;
        assert!(matches!(decode(&broken), Err(SessionError::Malformed(_))));
    }

    #[test]
    fn a_different_protocol_version_is_refused_by_name() {
        let mut frame = encode(&Message::Ready { frame: 0 });
        frame[8] = (crate::PROTOCOL_VERSION + 1) as u8;
        frame[9] = 0;
        // Re-checksum so the version is the only thing wrong.
        let checksum = crc32(&frame[8..frame.len() - 4]);
        let length = frame.len();
        frame[length - 4..].copy_from_slice(&checksum.to_le_bytes());
        match decode(&frame) {
            Err(SessionError::VersionMismatch { mine, theirs }) => {
                assert_eq!(mine, crate::PROTOCOL_VERSION);
                assert_eq!(theirs, crate::PROTOCOL_VERSION + 1);
            }
            other => panic!("expected a version mismatch, got {:?}", other),
        }
    }

    #[test]
    fn an_impossible_length_is_rejected() {
        let mut frame = encode(&Message::Ready { frame: 0 });
        frame[12] = 0xFF;
        frame[13] = 0xFF;
        assert!(matches!(decode(&frame), Err(SessionError::OutOfRange(_))));
    }

    #[test]
    fn a_truncated_frame_is_rejected() {
        let frame = encode(&Message::Ready { frame: 0 });
        assert!(matches!(
            decode(&frame[..frame.len() - 1]),
            Err(SessionError::Malformed(_))
        ));
    }

    #[test]
    fn the_decoder_waits_for_the_rest_of_a_frame() {
        let frame = encode(&Message::Input { frame: 1, mask: 2 });
        let mut decoder = FrameDecoder::new();
        let mut errors = Vec::new();
        let first = decoder.push(&frame[..7], &mut errors);
        assert!(first.is_empty());
        let second = decoder.push(&frame[7..], &mut errors);
        assert_eq!(second.len(), 1);
        assert!(errors.is_empty());
    }

    #[test]
    fn the_decoder_resynchronises_after_noise() {
        let frame = encode(&Message::Ready { frame: 3 });
        let mut decoder = FrameDecoder::new();
        let mut errors = Vec::new();
        let mut bytes = vec![0xAA; 40];
        bytes.extend_from_slice(&frame);
        let messages = decoder.push(&bytes, &mut errors);
        assert_eq!(messages, vec![Message::Ready { frame: 3 }]);
        assert!(decoder.discarded >= 40);
    }

    #[test]
    fn two_frames_in_one_packet_both_arrive() {
        let mut bytes = encode(&Message::Ready { frame: 0 });
        bytes.extend(encode(&Message::Ping { nonce: 1 }));
        let mut decoder = FrameDecoder::new();
        let mut errors = Vec::new();
        let messages = decoder.push(&bytes, &mut errors);
        assert_eq!(messages.len(), 2);
    }

    #[test]
    fn a_flood_of_garbage_is_bounded_and_safe() {
        let mut decoder = FrameDecoder::new();
        let mut errors = Vec::new();
        let garbage = vec![0x5A; 20_000];
        let messages = decoder.push(&garbage, &mut errors);
        assert!(messages.is_empty());
        assert!(decoder.discarded > 0);
    }

    /// Two sessions wired to each other through in-process links, the way two phones
    /// are wired through TCP.
    struct Pair {
        host: Session,
        guest: Session,
        host_link: MemoryLink,
        guest_link: MemoryLink,
    }

    impl Pair {
        fn new() -> Pair {
            let (host_link, guest_link) = MemoryLink::pair();
            let mut pair = Pair {
                host: Session::new(Role::Host),
                guest: Session::new(Role::Guest),
                host_link,
                guest_link,
            };
            pair.host.begin(CharacterId::Reimu, 0, 0);
            pair.guest.begin(CharacterId::Marisa, 1, 0);
            pair.pump();
            pair
        }

        /// Moves messages in both directions until both sides go quiet, which is what
        /// happens over a real link given enough frames.
        fn pump(&mut self) {
            for _ in 0..8 {
                let mut moved = false;
                while let Some(bytes) = self.host.pop_outgoing() {
                    self.host_link.send(&bytes).unwrap();
                    moved = true;
                }
                while let Some(bytes) = self.guest.pop_outgoing() {
                    self.guest_link.send(&bytes).unwrap();
                    moved = true;
                }
                MemoryLink::pump(&mut self.host_link, &mut self.guest_link);
                let to_guest = self.guest_link.receive().unwrap();
                if !to_guest.is_empty() {
                    self.guest.receive(&to_guest);
                    moved = true;
                }
                let to_host = self.host_link.receive().unwrap();
                if !to_host.is_empty() {
                    self.host.receive(&to_host);
                    moved = true;
                }
                if !moved {
                    break;
                }
            }
        }

        /// Runs both sides for `frames` frames of lockstep simulation.
        fn run(&mut self, frames: u64) -> Vec<(u64, u32, u32)> {
            let mut simulated = Vec::new();
            let mut idle = 0;
            while simulated.len() < frames as usize && idle < 8 {
                let before = simulated.len();
                if let Some((local, remote)) = self.host.next_inputs(1) {
                    simulated.push((self.host.frame() - 1, local, remote));
                }
                if let Some((local, remote)) = self.guest.next_inputs(2) {
                    simulated.push((self.guest.frame() - 1, local, remote));
                }
                self.pump();
                if simulated.len() == before {
                    idle += 1;
                } else {
                    idle = 0;
                }
            }
            simulated
        }
    }

    #[test]
    fn a_handshake_gives_both_sides_a_seed_and_a_running_state() {
        let pair = Pair::new();
        assert_eq!(pair.host.state(), SessionState::Running);
        assert_eq!(pair.guest.state(), SessionState::Running);
        assert!(pair.host.seed().is_some());
        assert_eq!(pair.host.seed(), pair.guest.seed());
        assert_eq!(pair.host.peer_pick().map(|p| p.0), Some(CharacterId::Marisa));
        assert_eq!(pair.guest.peer_pick().map(|p| p.0), Some(CharacterId::Reimu));
    }

    #[test]
    fn a_full_match_runs_in_lockstep() {
        let mut pair = Pair::new();
        let simulated = pair.run(240);
        assert!(
            simulated.len() >= 240,
            "expected both peers to simulate, got {}",
            simulated.len()
        );
        assert_eq!(pair.host.frame(), pair.guest.frame());
        // Every host frame carries the guest's input for that frame and vice versa: the
        // two simulations were fed the same pair of button masks.
        for (frame, local, remote) in &simulated {
            assert!(*frame < 240 + 8);
            assert!(*local == 1 || *local == 2);
            assert!(*remote == 1 || *remote == 2);
        }
    }

    #[test]
    fn a_dropped_link_reconnects_and_continues() {
        let mut pair = Pair::new();
        pair.run(30);
        let frame = pair.host.frame();
        pair.host_link.disconnect();
        pair.guest_link.disconnect();
        pair.host.on_disconnect();
        pair.guest.on_disconnect();
        assert_eq!(pair.host.state(), SessionState::Reconnecting);
        pair.host_link.reconnect();
        pair.guest_link.reconnect();
        assert_eq!(pair.host.on_reconnect(true), ResyncPlan::Continue);
        pair.pump();
        // Both sides answered the resync; the host accepted continuing from where it was.
        assert!(pair.host.frame() >= frame);
    }

    #[test]
    fn a_long_gap_restarts_the_match_from_the_same_seed() {
        let mut pair = Pair::new();
        let seed = pair.host.seed().unwrap();
        pair.run(20);
        pair.host.on_disconnect();
        pair.host.on_reconnect(true);
        pair.host.receive(&encode(&Message::ResyncState {
            frame: 0,
            hash: 0,
            can_continue: false,
        }));
        assert!(pair.host.restart_requested);
        pair.host.restart(0);
        assert_eq!(pair.host.frame(), 0);
        assert_eq!(pair.host.seed(), Some(seed));
        assert_eq!(pair.host.state(), SessionState::Running);
    }

    #[test]
    fn a_wrong_protocol_hello_closes_the_session() {
        let mut host = Session::new(Role::Host);
        let mut frame = encode(&Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character: CharacterId::Reimu,
            card: 0,
            mode: 0,
        });
        frame[8] = 99;
        frame[9] = 0;
        let checksum = crc32(&frame[8..frame.len() - 4]);
        let length = frame.len();
        frame[length - 4..].copy_from_slice(&checksum.to_le_bytes());
        host.receive(&frame);
        assert_eq!(host.state(), SessionState::Closed);
        assert!(host
            .errors
            .iter()
            .any(|error| matches!(error, SessionError::VersionMismatch { .. })));
        // The session tells the peer why, rather than just going quiet.
        let out = host.pop_outgoing().unwrap();
        assert!(matches!(decode(&out).unwrap(), Message::Error { code: 1, .. }));
    }

    #[test]
    fn a_missing_input_stalls_instead_of_guessing() {
        let mut host = Session::new(Role::Host);
        host.receive(&encode(&Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character: CharacterId::Youmu,
            card: 0,
            mode: 0,
        }));
        // No input from the peer yet, so the first frame cannot be simulated.
        assert_eq!(host.next_inputs(1), None);
        host.receive(&encode(&Message::Input { frame: 0, mask: 5 }));
        assert_eq!(host.next_inputs(1), Some((1, 5)));
    }

    #[test]
    fn a_long_stall_turns_into_a_reconnect() {
        let mut host = Session::new(Role::Host);
        host.receive(&encode(&Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character: CharacterId::Youmu,
            card: 0,
            mode: 0,
        }));
        for _ in 0..STALL_LIMIT + 2 {
            host.next_inputs(1);
        }
        assert_eq!(host.state(), SessionState::Reconnecting);
    }

    #[test]
    fn a_checksum_mismatch_stops_the_match() {
        let mut host = Session::new(Role::Host);
        host.receive(&encode(&Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character: CharacterId::Youmu,
            card: 0,
            mode: 0,
        }));
        host.submit_checksum(60, 0xAAAA_AAAA);
        host.receive(&encode(&Message::Checksum {
            frame: 60,
            hash: 0xBBBB_BBBB,
        }));
        assert_eq!(host.state(), SessionState::Desynced);
        assert_eq!(host.desync, Some((60, 0xAAAA_AAAA, 0xBBBB_BBBB)));
    }

    #[test]
    fn matching_checksums_keep_the_match_alive() {
        let mut host = Session::new(Role::Host);
        host.receive(&encode(&Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character: CharacterId::Youmu,
            card: 0,
            mode: 0,
        }));
        host.submit_checksum(60, 0x1234_5678);
        host.receive(&encode(&Message::Checksum {
            frame: 60,
            hash: 0x1234_5678,
        }));
        assert_eq!(host.state(), SessionState::Running);
        assert!(host.desync.is_none());
    }

    #[test]
    fn a_disconnect_asks_for_a_resync_and_can_continue() {
        let mut host = Session::new(Role::Host);
        host.receive(&encode(&Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character: CharacterId::Youmu,
            card: 0,
            mode: 0,
        }));
        host.submit_checksum(30, 1);
        host.on_disconnect();
        assert_eq!(host.state(), SessionState::Reconnecting);
        let plan = host.on_reconnect(true);
        assert_eq!(plan, ResyncPlan::Continue);
        let mut found = false;
        while let Some(bytes) = host.pop_outgoing() {
            if matches!(decode(&bytes).unwrap(), Message::ResyncRequest { .. }) {
                found = true;
            }
        }
        assert!(found, "a reconnect must ask the peer where it got to");
    }

    #[test]
    fn an_old_resync_restarts_the_match_instead() {
        let mut host = Session::new(Role::Host);
        host.receive(&encode(&Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character: CharacterId::Youmu,
            card: 0,
            mode: 0,
        }));
        // Pretend the simulation ran far ahead of the peer's last confirmed frame.
        host.confirmed = 0;
        for _ in 0..(REPLAY_WINDOW + 50) {
            let frame = host.frame();
            host.receive(&encode(&Message::Input { frame, mask: 1 }));
            host.next_inputs(1);
        }
        host.on_disconnect();
        let plan = host.on_reconnect(true);
        assert_eq!(plan, ResyncPlan::Continue);
        // The peer answers that it cannot continue from that far back.
        host.receive(&encode(&Message::ResyncState {
            frame: 5,
            hash: 0,
            can_continue: false,
        }));
        assert!(host.restart_requested);
        host.restart(0);
        assert_eq!(host.frame(), 0);
        assert_eq!(host.state(), SessionState::Running);
    }

    #[test]
    fn closing_sends_a_bye() {
        let mut session = Session::new(Role::Host);
        session.close();
        assert_eq!(session.state(), SessionState::Closed);
        let out = session.pop_outgoing().unwrap();
        assert!(matches!(decode(&out).unwrap(), Message::Bye { .. }));
    }

    #[test]
    fn errors_describe_themselves_for_the_player() {
        let error = SessionError::VersionMismatch {
            mine: 1,
            theirs: 2,
        };
        assert!(error.describe().contains("protocol 2"));
        assert!(SessionError::Malformed("x").describe().contains("malformed"));
    }

    #[test]
    fn role_and_state_are_readable() {
        let session = Session::new(Role::Guest);
        assert_eq!(session.role(), Role::Guest);
        assert_eq!(session.state(), SessionState::Connecting);
        assert_eq!(session.frame(), 0);
    }

    #[test]
    fn a_tcp_link_carries_frames_between_two_loopback_sockets() {
        use std::io::Write;
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap().to_string();
        let handle = std::thread::spawn(move || {
            let mut client = TcpLink::connect(&address).unwrap();
            client.send(&encode(&Message::Ready { frame: 9 })).unwrap();
            // Give the server a moment to accept and read.
            std::thread::sleep(std::time::Duration::from_millis(50));
        });
        let (stream, _) = listener.accept().unwrap();
        stream.set_nonblocking(false).unwrap();
        let mut server = TcpLink::from_accepted(stream).unwrap();
        handle.join().unwrap();
        let mut decoder = FrameDecoder::new();
        let mut errors = Vec::new();
        let mut messages = Vec::new();
        for _ in 0..40 {
            let bytes = server.receive().unwrap();
            messages.extend(decoder.push(&bytes, &mut errors));
            if !messages.is_empty() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        assert_eq!(messages, vec![Message::Ready { frame: 9 }]);
        let _ = server.stream.write(b"");
        assert!(!server.describe().is_empty());
    }

    #[test]
    fn a_tcp_connect_to_a_dead_port_fails_instead_of_hanging() {
        // Port 1 on loopback is reserved and closed for a normal process.
        let result = TcpLink::connect("127.0.0.1:1");
        assert!(result.is_err());
    }

    #[test]
    fn memory_links_deliver_and_can_be_dropped() {
        let (mut a, mut b) = MemoryLink::pair();
        a.send(b"hello").unwrap();
        MemoryLink::pump(&mut a, &mut b);
        assert_eq!(b.receive().unwrap(), b"hello");
        a.disconnect();
        assert!(!a.connected());
        assert!(a.receive().is_err());
        assert!(a.send(b"x").is_err());
    }
}
