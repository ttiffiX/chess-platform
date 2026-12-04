# chess-platform

Backend of an online chess platform: real-time games between two players, game history, and post-game analysis.

## Authentication
- Google sign-in (OAuth2)
- JWT access token + refresh token in an HttpOnly cookie
- Refresh tokens are rotated and stored in Redis

## Matchmaking
- Automatic pairing by time control: Unlimited, Bullet, Blitz, Rapid, Classical
- Optional per-move increment
- Find and cancel a search

## Live Gameplay
- Real-time play over WebSocket (STOMP)
- Moves, draw offers (offer / accept / decline), resignation, timeout claims
- Server-side clocks with increment; games end automatically when time runs out
- Resume a game in progress after a page reload

## Chess Engine
- Custom engine with the full rules: castling, en passant, promotion
- Check, checkmate, stalemate
- Draws: insufficient material, fifty-move rule, threefold repetition, agreement
- Verified with perft tests

## Game History
- Paginated history stored in MongoDB
- Result shown from the player's point of view, with opponent details

## Game Analysis
- Rebuild a full game from its saved moves
- Analyze any move from any position (stateless), to explore variations

## Reliability
- Games are backed up on Redis
- Automatic recovery and retry when saving history fails
- Periodic job ends timed-out games and cleans up finished sessions

## Security
- JWT authentication for REST and WebSocket
- Role-based authorization
- WebSocket frame size limits

## Tech Stack
Java 25 · Spring Boot · Spring Security · WebSocket (STOMP) · MongoDB · Redis