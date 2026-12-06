# chess-platform

Backend of an online chess platform: real-time games, game history and post-game analysis.

## Authentication

- Google sign-in (OAuth2)
- JWT access token + refresh token cookie
- Refresh token rotation
- Sign-in fallback when Redis is down

## Matchmaking

- Automatic pairing by time control
- Bullet, Blitz, Rapid, Classical
- Cancel search

## Live Gameplay

- Real-time play over WebSocket (STOMP)
- Draw offers, resignation, timeout claims
- Server-side clocks with increment
- Resume game in progress

## Chess Engine

- Full chess rules
- Castling, en passant, promotion
- Checkmate, stalemate, draw rules
- Perft-verified

## Game History

- Paginated history
- Result and opponent details
- Interrupted game marking

## Game Analysis

- Game replay
- Analyze any move from any position

## Reliability

- Game backup and recovery on Redis
- Save retry with backoff
- Timed-out game sweeper
- Health check
- Redis outage handling

## Security

- JWT for REST and WebSocket
- Role-based authorization
- WebSocket frame size limits

## Tech Stack

Java 25 · Spring Boot · Spring Security · WebSocket (STOMP) · MongoDB · Redis