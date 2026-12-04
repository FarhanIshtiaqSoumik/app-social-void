import { beforeAll, describe, expect, it } from 'vitest';
import { createHarness, type Harness } from './harness';

let h: Harness;
let alice: { token: string; id: string; username: string };
let bob: { token: string; id: string; username: string };
let carol: { token: string; id: string; username: string };

const ok = (r: { status: number; json: any }, status = 200) => {
  if (r.status !== status) throw new Error(`expected ${status}, got ${r.status}: ${JSON.stringify(r.json)}`);
  return r.json.data;
};
const uuid = () => crypto.randomUUID();

beforeAll(async () => {
  h = await createHarness();
  alice = await h.signUp('alice');
  bob = await h.signUp('bob');
  carol = await h.signUp('carol');
});

describe('envelope and auth', () => {
  it('health reports database ok', async () => {
    const r = await h.request('/api/v1/health');
    expect(r.status).toBe(200);
    expect(r.json.data.checks.database).toBe('ok');
  });
  it('rejects missing token with AUTH_REQUIRED envelope', async () => {
    const r = await h.request('/api/v1/users/me');
    expect(r.status).toBe(401);
    expect(r.json.success).toBe(false);
    expect(r.json.error.code).toBe('AUTH_REQUIRED');
    expect(r.json.meta.request_id).toBeTruthy();
  });
  it('requires a device id', async () => {
    const r = await h.request('/api/v1/users/me', { token: alice.token, device: 'nope' });
    expect(r.json.error.code).toBe('VALIDATION_ERROR');
  });
  it('unknown routes return RESOURCE_NOT_FOUND', async () => {
    const r = await h.request('/api/v1/nope', { token: alice.token });
    expect(r.status).toBe(404);
    expect(r.json.error.code).toBe('RESOURCE_NOT_FOUND');
  });
  it('rejects taken usernames', async () => {
    const r = await h.request(`/api/v1/users/check-username?username=${alice.username}`, { token: bob.token });
    expect(r.status).toBe(200);
    expect(r.json.data.available).toBe(false);
  });
  it('lists sessions and settings', async () => {
    ok(await h.request('/api/v1/users/me/sessions', { token: alice.token }));
    const s = ok(await h.request('/api/v1/settings', { token: alice.token }));
    expect(s.theme).toBeDefined();
    ok(await h.request('/api/v1/settings', { method: 'PATCH', token: alice.token, body: { theme: 'dark' } }));
    ok(await h.request('/api/v1/devices/fcm-token', { method: 'PUT', token: bob.token, body: { token: 'fcm-bob-token-1234567890' } }));
  });
});

describe('social graph and content', () => {
  let postId: string;
  let commentId: string;

  it('updates profile with version conflict detection', async () => {
    const p = ok(await h.request(`/api/v1/profiles/${alice.username}`, { token: alice.token }));
    const version = p.version ?? p.profile?.version;
    expect(version).toBeTypeOf('number');
    ok(await h.request('/api/v1/profiles/me', { method: 'PATCH', token: alice.token, body: { bio: 'Hello **world**', version } }));
    const r = await h.request('/api/v1/profiles/me', { method: 'PATCH', token: alice.token, body: { bio: 'stale', version } });
    expect(r.status).toBe(409);
    expect(r.json.error.code).toBe('RESOURCE_CONFLICT');
  });

  it('follows, creates posts, and builds feeds', async () => {
    ok(await h.request(`/api/v1/profiles/${alice.id}/follow`, { method: 'POST', token: bob.token }));
    const created = ok(await h.request('/api/v1/posts', { method: 'POST', token: alice.token, body: { content: `Hi @${bob.username} #voidlife`, client_post_id: 'client-post-1' } }), 201);
    postId = created.id;
    const again = ok(await h.request('/api/v1/posts', { method: 'POST', token: alice.token, body: { content: 'other', client_post_id: 'client-post-1' } }));
    expect(again.id).toBe(postId);
    const feed = ok(await h.request('/api/v1/feed?scope=following', { token: bob.token }));
    expect(feed.items.map((p: any) => p.id)).toContain(postId);
    ok(await h.request('/api/v1/feed', { token: carol.token }));
    ok(await h.request(`/api/v1/profiles/${alice.id}/posts`, { token: carol.token }));
    ok(await h.request(`/api/v1/profiles/${alice.id}/followers`, { token: carol.token }));
    ok(await h.request('/api/v1/hashtags/voidlife/posts', { token: carol.token }));
    const dup = await h.request('/api/v1/posts', { method: 'POST', token: alice.token, body: { content: `Hi @${bob.username} #voidlife` } });
    expect(dup.status).toBe(409);
  });

  it('reacts, saves, shares, comments, replies and pins', async () => {
    ok(await h.request(`/api/v1/posts/${postId}/reactions`, { method: 'POST', token: bob.token, body: { reaction: 'love' } }));
    ok(await h.request(`/api/v1/posts/${postId}/reactions`, { token: alice.token }));
    ok(await h.request(`/api/v1/posts/${postId}/save`, { method: 'POST', token: bob.token }));
    ok(await h.request('/api/v1/saved', { token: bob.token }));
    ok(await h.request(`/api/v1/posts/${postId}/share`, { method: 'POST', token: bob.token }));
    const comment = await h.request(`/api/v1/posts/${postId}/comments`, { method: 'POST', token: bob.token, body: { content: 'Nice post' } });
    commentId = ok(comment, 201).id;
    const reply = ok(await h.request(`/api/v1/comments/${commentId}/replies`, { method: 'POST', token: carol.token, body: { content: 'agreed' } }), 201);
    const nested = ok(await h.request(`/api/v1/comments/${reply.id}/replies`, { method: 'POST', token: alice.token, body: { content: 'thanks' } }), 201);
    expect(nested.parent_comment_id ?? nested.parent_id).toBe(commentId);
    ok(await h.request(`/api/v1/comments/${commentId}/replies`, { token: alice.token }));
    ok(await h.request(`/api/v1/comments/${commentId}/reactions`, { method: 'POST', token: alice.token, body: { reaction: 'like' } }));
    ok(await h.request(`/api/v1/posts/${postId}/pinned-comment`, { method: 'POST', token: alice.token, body: { comment_id: commentId } }));
    const list = ok(await h.request(`/api/v1/posts/${postId}/comments`, { token: carol.token }));
    expect(list.pinned.id).toBe(commentId);
    ok(await h.request(`/api/v1/comments/${commentId}`, { method: 'PATCH', token: bob.token, body: { content: 'Nice post!' } }));
    const post = ok(await h.request(`/api/v1/posts/${postId}`, { token: carol.token }));
    expect(post.reaction_count ?? post.counts?.reactions).toBeGreaterThanOrEqual(1);
  });

  it('notifies mentions and comments', async () => {
    const n = ok(await h.request('/api/v1/notifications', { token: bob.token }));
    expect(n.items.length).toBeGreaterThan(0);
    const an = ok(await h.request('/api/v1/notifications', { token: alice.token }));
    expect(an.unread_count).toBeGreaterThan(0);
    ok(await h.request(`/api/v1/notifications/${an.items[0].id}/read`, { method: 'POST', token: alice.token }));
    ok(await h.request('/api/v1/notifications/read-all', { method: 'POST', token: alice.token }));
  });

  it('searches and computes trending', async () => {
    const s = ok(await h.request(`/api/v1/search?q=${alice.username.slice(0, 4)}`, { token: carol.token }));
    expect(s.people.length).toBeGreaterThan(0);
    const sp = ok(await h.request('/api/v1/search?q=voidlife&type=posts', { token: carol.token }));
    expect(sp.posts.length).toBeGreaterThan(0);
    ok(await h.request('/api/v1/search?q=%25_%27&type=all', { token: carol.token }));
    const t = ok(await h.request('/api/v1/trending', { token: carol.token }));
    expect(t.posts.map((p: any) => p.id)).toContain(postId);
    ok(await h.request('/api/v1/trending?type=hashtags', { token: carol.token }));
    ok(await h.request('/api/v1/trending?type=topics', { token: carol.token }));
    ok(await h.request('/api/v1/trending?type=people', { token: carol.token }));
  });

  it('private posts are hidden from non-authors', async () => {
    const p = ok(await h.request('/api/v1/posts', { method: 'POST', token: alice.token, body: { content: 'secret', visibility: 'private' } }), 201);
    expect((await h.request(`/api/v1/posts/${p.id}`, { token: bob.token })).status).toBe(404);
    ok(await h.request(`/api/v1/posts/${p.id}`, { method: 'PATCH', token: alice.token, body: { content: 'secret edited' } }));
    ok(await h.request(`/api/v1/posts/${p.id}`, { method: 'DELETE', token: alice.token }));
  });

  it('reports and moderates', async () => {
    const admin = await h.signUp('admin', { email: 'admin@example.com' });
    const spam = ok(await h.request('/api/v1/posts', { method: 'POST', token: carol.token, body: { content: 'buy now spam' } }), 201);
    const rep = ok(await h.request('/api/v1/reports', { method: 'POST', token: bob.token, body: { target_type: 'post', target_id: spam.id, reason: 'spam' } }), 201);
    const again = await h.request('/api/v1/reports', { method: 'POST', token: bob.token, body: { target_type: 'post', target_id: spam.id, reason: 'spam' } });
    expect(again.status).toBe(409);
    expect((await h.request('/api/v1/admin/reports', { token: bob.token })).status).toBe(403);
    // first request bootstraps the admin role from ADMIN_EMAILS
    const list = ok(await h.request('/api/v1/admin/reports', { token: admin.token }));
    expect(list.items.length).toBeGreaterThan(0);
    ok(await h.request(`/api/v1/admin/reports/${rep.id}/resolve`, { method: 'POST', token: admin.token, body: { action: 'remove_content', reason: 'spam' } }));
    expect((await h.request(`/api/v1/posts/${spam.id}`, { token: bob.token })).status).toBe(404);
    ok(await h.request(`/api/v1/admin/content/post/${spam.id}/restore`, { method: 'POST', token: admin.token }));
    ok(await h.request(`/api/v1/admin/users/${carol.id}`, { token: admin.token }));
  });
});

describe('messaging', () => {
  let convId: string;
  let firstMessageId: string;

  it('creates a direct conversation idempotently', async () => {
    const c1 = ok(await h.request('/api/v1/conversations', { method: 'POST', token: alice.token, body: { user_id: bob.id } }));
    const c2 = ok(await h.request('/api/v1/conversations', { method: 'POST', token: bob.token, body: { user_id: alice.id } }));
    expect(c1.id).toBe(c2.id);
    convId = c1.id;
  });

  it('sends with client_message_id idempotency and sequences', async () => {
    const cmid = 'msg-' + uuid();
    const m1 = await h.request(`/api/v1/conversations/${convId}/messages`, { method: 'POST', token: alice.token, body: { client_message_id: cmid, content: 'hello bob' } });
    const first = ok(m1, 201);
    firstMessageId = first.id;
    const dup = ok(await h.request(`/api/v1/conversations/${convId}/messages`, { method: 'POST', token: alice.token, body: { client_message_id: cmid, content: 'hello bob' } }));
    expect(dup.id).toBe(first.id);
    expect(dup.duplicate).toBe(true);
    const second = ok(await h.request(`/api/v1/conversations/${convId}/messages`, { method: 'POST', token: bob.token, body: { client_message_id: 'msg-' + uuid(), content: 'hey alice' } }), 201);
    expect(second.sequence).toBe(first.sequence + 1);
    expect(h.events.some((e) => e.userId === bob.id && e.event.type === 'message.new')).toBe(true);
    expect(h.pushes.length).toBeGreaterThan(0);
    expect(JSON.stringify(h.pushes)).not.toContain('Bearer');
  });

  it('syncs after a sequence and lists with unread counts', async () => {
    const page = ok(await h.request(`/api/v1/conversations/${convId}/messages?after_sequence=1`, { token: alice.token }));
    expect(page.items.length).toBe(1);
    const latest = ok(await h.request(`/api/v1/conversations/${convId}/messages`, { token: alice.token }));
    expect(latest.items.length).toBe(2);
    const list = ok(await h.request('/api/v1/conversations', { token: alice.token }));
    expect(list.items[0].unread_count).toBe(1);
    ok(await h.request(`/api/v1/conversations/${convId}/read`, { method: 'POST', token: alice.token, body: { up_to_sequence: 2 } }));
    const after = ok(await h.request('/api/v1/conversations', { token: alice.token }));
    expect(after.items[0].unread_count).toBe(0);
    ok(await h.request(`/api/v1/messages/${firstMessageId}/delivered`, { method: 'POST', token: bob.token }));
  });

  it('edits, deletes, mutes, archives, pins', async () => {
    const edited = ok(await h.request(`/api/v1/messages/${firstMessageId}`, { method: 'PATCH', token: alice.token, body: { content: 'hello bob!' } }));
    expect(edited.edited_at).toBeTruthy();
    expect((await h.request(`/api/v1/messages/${firstMessageId}`, { method: 'PATCH', token: bob.token, body: { content: 'x' } })).status).toBe(403);
    ok(await h.request(`/api/v1/conversations/${convId}/mute`, { method: 'POST', token: bob.token, body: { value: true } }));
    ok(await h.request(`/api/v1/conversations/${convId}/pin`, { method: 'POST', token: bob.token, body: { value: true } }));
    ok(await h.request(`/api/v1/conversations/${convId}/archive`, { method: 'POST', token: bob.token, body: { value: false } }));
    const changed = ok(await h.request(`/api/v1/conversations/${convId}/messages?changed_since=${encodeURIComponent(new Date(Date.now() - 60000).toISOString())}`, { token: bob.token }));
    expect(changed.items.length).toBeGreaterThan(0);
    const deleted = ok(await h.request(`/api/v1/messages/${firstMessageId}`, { method: 'DELETE', token: alice.token }));
    expect(deleted.is_deleted).toBe(true);
    ok(await h.request(`/api/v1/messages/${firstMessageId}/report`, { method: 'POST', token: bob.token, body: { reason: 'harassment' } }), 201);
  });

  it('outsiders cannot read the conversation', async () => {
    const r = await h.request(`/api/v1/conversations/${convId}/messages`, { token: carol.token });
    expect([403, 404]).toContain(r.status);
  });

  it('blocking stops messaging', async () => {
    ok(await h.request(`/api/v1/blocks/${alice.id}`, { method: 'POST', token: bob.token }));
    ok(await h.request('/api/v1/blocks', { token: bob.token }));
    const r = await h.request(`/api/v1/conversations/${convId}/messages`, { method: 'POST', token: alice.token, body: { client_message_id: 'msg-' + uuid(), content: 'are you there' } });
    expect(r.status).toBe(403);
    ok(await h.request(`/api/v1/blocks/${alice.id}`, { method: 'DELETE', token: bob.token }));
  });
});

describe('media', () => {
  const png = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 73, 72, 68, 82]);

  it('runs the upload-intent → upload → complete → signed content flow', async () => {
    const intent = ok(await h.request('/api/v1/media/upload-intent', { method: 'POST', token: alice.token, body: { purpose: 'post_image', mime_type: 'image/png', size_bytes: png.byteLength } }), 201);
    const uploadPath = new URL(intent.upload_url).pathname + new URL(intent.upload_url).search;
    (globalThis as any).FixedLengthStream ??= class { readable: ReadableStream; writable: WritableStream; constructor() { const t = new TransformStream(); this.readable = t.readable; this.writable = t.writable; } };
    ok(await h.request(uploadPath, { method: 'PUT', body: png, headers: { 'content-type': 'image/png', 'content-length': String(png.byteLength) } }));
    const done = ok(await h.request(`/api/v1/media/${intent.media_id}/complete`, { method: 'POST', token: alice.token, body: {} }));
    expect(done.status).toBe('ready');
    const post = ok(await h.request('/api/v1/posts', { method: 'POST', token: alice.token, body: { content: 'with image', media_ids: [intent.media_id] } }), 201);
    const url = post.media[0].url as string;
    const res = await h.request(new URL(url).pathname + new URL(url).search);
    expect(res.status).toBe(200);
    const tampered = await h.request(new URL(url).pathname + new URL(url).search.replace(/sig=./, 'sig=0'));
    expect(tampered.status).toBe(403);
  });

  it('rejects oversized and mismatched files', async () => {
    const big = await h.request('/api/v1/media/upload-intent', { method: 'POST', token: alice.token, body: { purpose: 'avatar', mime_type: 'image/png', size_bytes: 6 * 1024 * 1024 } });
    expect(big.status).toBe(413);
    const bad = await h.request('/api/v1/media/upload-intent', { method: 'POST', token: alice.token, body: { purpose: 'avatar', mime_type: 'application/x-msdownload', size_bytes: 100 } });
    expect(bad.json.error.code).toBe('MEDIA_UNSUPPORTED');
  });

  it('the GIF resolver refuses private and non-https targets', async () => {
    for (const url of ['http://example.com/a.gif', 'https://127.0.0.1/a.gif', 'https://169.254.169.254/latest', 'https://localhost/a.gif', 'https://user:pw@example.com/a.gif']) {
      const r = ok(await h.request('/api/v1/media/resolve-gif', { method: 'POST', token: alice.token, body: { url } }));
      expect(r.resolved).toBe(false);
    }
  });
});

describe('account', () => {
  it('exports data', async () => {
    const r = await h.request('/api/v1/users/me/export', { token: carol.token });
    expect(r.status).toBe(200);
  });
  it('rate limits with Retry-After', async () => {
    let last: any;
    for (let i = 0; i < 40; i++) {
      last = await h.request('/api/v1/search?q=abc', { token: carol.token });
      if (last.status === 429) break;
    }
    expect(last.status).toBe(429);
    expect(last.headers.get('retry-after')).toBeTruthy();
    expect(last.json.error.retryable).toBe(true);
  });
});
