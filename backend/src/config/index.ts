/**
 * Application policies. These are Social Void's own starting limits (PRD §11, §12) — not limits
 * imposed by Cloudflare, Firebase or the database provider. Tune them here.
 */
export interface RateLimitPolicy {
  limit: number;
  windowSeconds: number;
}

export const RATE_LIMITS = {
  register: { limit: 3, windowSeconds: 3600 },
  profileUpdate: { limit: 10, windowSeconds: 3600 },
  usernameChange: { limit: 2, windowSeconds: 30 * 24 * 3600 },
  createPost: { limit: 10, windowSeconds: 3600 },
  editPost: { limit: 20, windowSeconds: 3600 },
  comment: { limit: 30, windowSeconds: 600 },
  reaction: { limit: 60, windowSeconds: 60 },
  follow: { limit: 30, windowSeconds: 3600 },
  newConversation: { limit: 20, windowSeconds: 3600 },
  message: { limit: 30, windowSeconds: 60 },
  upload: { limit: 10, windowSeconds: 600 },
  gifResolve: { limit: 20, windowSeconds: 60 },
  search: { limit: 30, windowSeconds: 60 },
  report: { limit: 5, windowSeconds: 3600 },
  fcmToken: { limit: 10, windowSeconds: 3600 },
  block: { limit: 30, windowSeconds: 3600 },
  export: { limit: 3, windowSeconds: 3600 },
  typing: { limit: 40, windowSeconds: 60 },
} satisfies Record<string, RateLimitPolicy>;

export type RateLimitName = keyof typeof RATE_LIMITS;

export type MediaPurpose =
  | 'avatar' | 'banner' | 'post_image' | 'post_video' | 'post_gif'
  | 'chat_image' | 'chat_video' | 'chat_gif' | 'chat_file' | 'thumbnail';

const MB = 1024 * 1024;

export const MEDIA_POLICIES: Record<MediaPurpose, { maxBytes: number; mimeTypes: string[]; access: 'public' | 'private' }> = {
  avatar: { maxBytes: 5 * MB, mimeTypes: ['image/jpeg', 'image/png', 'image/webp'], access: 'public' },
  banner: { maxBytes: 10 * MB, mimeTypes: ['image/jpeg', 'image/png', 'image/webp'], access: 'public' },
  post_image: { maxBytes: 15 * MB, mimeTypes: ['image/jpeg', 'image/png', 'image/webp'], access: 'public' },
  post_gif: { maxBytes: 10 * MB, mimeTypes: ['image/gif'], access: 'public' },
  post_video: { maxBytes: 50 * MB, mimeTypes: ['video/mp4', 'video/webm', 'video/quicktime', 'video/3gpp'], access: 'public' },
  thumbnail: { maxBytes: 2 * MB, mimeTypes: ['image/jpeg', 'image/webp', 'image/png'], access: 'public' },
  chat_image: { maxBytes: 15 * MB, mimeTypes: ['image/jpeg', 'image/png', 'image/webp'], access: 'private' },
  chat_gif: { maxBytes: 10 * MB, mimeTypes: ['image/gif'], access: 'private' },
  chat_video: { maxBytes: 50 * MB, mimeTypes: ['video/mp4', 'video/webm', 'video/quicktime', 'video/3gpp'], access: 'private' },
  chat_file: {
    maxBytes: 25 * MB,
    mimeTypes: [
      'application/pdf', 'text/plain', 'application/zip', 'application/json', 'text/csv',
      'application/msword', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
      'application/vnd.ms-excel', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      'application/vnd.ms-powerpoint', 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
      'audio/mpeg', 'audio/mp4', 'audio/ogg', 'image/jpeg', 'image/png', 'image/webp', 'image/gif', 'video/mp4',
    ],
    access: 'private',
  },
};

/** Lifetimes for signed media URLs. Public URLs are bucketed so cached images keep stable URLs. */
export const MEDIA_URL_TTL = {
  publicSeconds: 24 * 3600,
  privateSeconds: 3600,
  uploadSeconds: 15 * 60,
};

export const TRENDING = {
  windowHours: 72,
  weights: { reactions: 1.0, comments: 2.0, participants: 1.5, shares: 2.5 },
  decayAlpha: 1.5,
  minReportsToExclude: 3,
};

export const LIMITS = {
  pageSizeDefault: 20,
  pageSizeMax: 50,
  messagePageMax: 100,
  maxSocketsPerUser: 5,
  presenceTtlSeconds: 120,
  recentAuthSeconds: 5 * 60,
  duplicatePostWindowSeconds: 600,
  repeatedMessageLimit: 5,
};

export const NOTIFICATION_EVENTS = [
  'new_follower', 'follow_request', 'follow_accepted', 'post_reaction', 'comment',
  'reply', 'mention', 'new_message', 'security',
] as const;
export type NotificationEvent = (typeof NOTIFICATION_EVENTS)[number] | 'moderation';
