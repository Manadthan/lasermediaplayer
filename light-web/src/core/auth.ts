/** FEAT-070 S1 / S10 — connexion Google par redirection, sans serveur ni secret : jeton d'accès d'environ 1 h. */
export const SCOPE = "https://www.googleapis.com/auth/drive.readonly";
export interface Token { value: string; expiresAt: number }

export function authorizeUrl(clientId: string, redirect: string, state: string): string {
  const q = new URLSearchParams({ client_id: clientId, redirect_uri: redirect, response_type: "token", scope: SCOPE, state, include_granted_scopes: "false" });
  return `https://accounts.google.com/o/oauth2/v2/auth?${q}`;
}

/** Retour de Google dans le fragment de l'adresse : jeton, message d'erreur, ou null si ce n'en est pas un. */
export function parseReturn(hash: string, expectedState: string | null, now: number): Token | string | null {
  const q = new URLSearchParams(hash.replace(/^#/, ""));
  if (!q.has("state") || !(q.has("access_token") || q.has("error"))) return null;
  if (!expectedState || q.get("state") !== expectedState) return "Connexion refusée : réponse inattendue. Recommencer.";
  const error = q.get("error");
  if (error) return error === "access_denied" ? "Connexion annulée." : `Google a refusé la connexion (${error}).`;
  if (!(q.get("scope") ?? "").split(" ").includes(SCOPE)) return "La lecture de Google Drive n'a pas été autorisée : cocher la case demandée par Google.";
  return { value: q.get("access_token")!, expiresAt: now + Number(q.get("expires_in") ?? 3600) * 1000 };
}

/** ID client retrouvé dans le texte collé : espaces, retours à la ligne, caractères invisibles, guillemets ou https:// en trop admis. */
export const clientIdIn = (s: string) => /\d[\w-]*\.apps\.googleusercontent\.com/i.exec(s.replace(/[\s\u200b-\u200f\u2060\ufeff]/g, ""))?.[0].toLowerCase() ?? null;
