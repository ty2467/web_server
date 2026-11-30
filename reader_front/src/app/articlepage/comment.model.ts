/** Wire contract for /api/articles/{slug}/comments — mirrors ArticleCommentController. */

export interface ArticleComment {
  id: number;
  body: string;
  /** ISO 8601 with offset. */
  createdAt: string;
  /** Present only on the POST response. */
  deleteToken?: string;
}

/* ---------- delete tokens, kept per-browser ---------- */

const TOKEN_KEY = 'phx.commentDeleteTokens';

function readTokens(): Record<string, string> {
  try {
    return JSON.parse(localStorage.getItem(TOKEN_KEY) ?? '{}') ?? {};
  } catch {
    return {};
  }
}

function writeTokens(map: Record<string, string>): void {
  try {
    localStorage.setItem(TOKEN_KEY, JSON.stringify(map));
  } catch {
    /* storage unavailable — comment just won't be deletable from this browser */
  }
}

export function getDeleteToken(id: number): string | null {
  return readTokens()[id] ?? null;
}

export function saveDeleteToken(id: number, token: string): void {
  const map = readTokens();
  map[id] = token;
  writeTokens(map);
}

export function dropDeleteToken(id: number): void {
  const map = readTokens();
  delete map[id];
  writeTokens(map);
}

export interface CommentPage {
  comments: ArticleComment[];
  hasMore: boolean;
  total: number;
}

export const COMMENT_MAX_CHARS = 1000;

/** Same character set as ALLOWED / HAS_LETTER on the server. */
const COMMENT_ALLOWED = /^[\p{Script=Han}\p{Script=Latin}\p{Nd}\p{P}\p{Sm}\p{Sc}^` 　\n]+$/u;
const COMMENT_HAS_LETTER = /[\p{Script=Han}\p{Script=Latin}]/u;

/** Same steps as ArticleCommentController.normalize. */
export function normalizeComment(raw: string): string {
  return raw
    .normalize('NFC')
    .replace(/\r\n?/g, '\n')
    .replace(/\t/g, ' ')
    .trim()
    .replace(/\n{3,}/g, '\n\n');
}

/** Code points, matching the server's codePointCount. */
export function commentLength(s: string): number {
  return [...s].length;
}

export type CommentProblem = 'empty' | 'length' | 'chars';

export function checkComment(normalized: string): CommentProblem | null {
  if (!normalized) return 'empty';
  if (commentLength(normalized) > COMMENT_MAX_CHARS) return 'length';
  if (!COMMENT_ALLOWED.test(normalized) || !COMMENT_HAS_LETTER.test(normalized)) return 'chars';
  return null;
}
