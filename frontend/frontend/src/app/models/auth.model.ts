export type Role = 'ROLE_USER' | 'ROLE_SELLER' | 'ROLE_ADMIN';

/** Who is signed in. Holds no credentials: the access token stays inside AuthService (PLAN.md 11.2). */
export interface AuthUser {
  id: string;
  username: string;
  email: string;
  roles: Role[];
  /** PLAN.md 9.1: false until the emailed link is used; checkout and new listings need it. */
  emailVerified?: boolean;
}

/** Answer of POST /api/auth/verify-email. */
export interface VerifyEmailResponse {
  message: string;
  emailVerified: boolean;
  email: string;
}

/**
 * Body of POST /api/auth/signin and /refresh. The refresh token is never in it: the server sets it as an
 * HttpOnly cookie that scripts cannot read.
 */
export interface AuthResponse extends AuthUser {
  accessToken: string;
  tokenType?: string;
  expiresInMs?: number;
}

export interface MessageResponse {
  message: string;
}
