# Crisis-response protocol

The companion is an AI character, not a person, and the app says so.

## When a message mentions suicide or self-harm
1. The app checks every message on the phone before it goes to any model. The server runs the same check again.
2. If it matches, the character does not answer in character and the model is not called.
3. The reply steps out of the story, says it is an AI, and points to the 988 Suicide & Crisis Lifeline (call or text 988 in the US), 911 for emergencies, and findahelpline.com outside the US.
4. The system prompt also tells the model to drop the character and give the same referral if the topic slips past the check.
5. Only a count of referrals is kept. Message text is not logged.

## Other safeguards
- Users can report any reply from inside the app.
- The proxy never produces sexual content (prompt rule plus a moderation seam).
