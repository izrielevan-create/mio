// Moderation seam (placeholder). server.mjs asks `classify(text, kind)` on every route and treats a throw as "blocked".
// kind: chat_in | chat_out | tts | summary_out. Return { blocked: boolean, reason?: string }.
// The production classifier and its term lists are not part of this public tree. Plug in your own (a local rules list,
// or a hosted moderation API) before putting this proxy in front of real users.
export function classify(text, _kind) {
  const t = String(text ?? '');
  if (t.length > 20_000) return { blocked: true, reason: 'too long' };
  return { blocked: false };
}
