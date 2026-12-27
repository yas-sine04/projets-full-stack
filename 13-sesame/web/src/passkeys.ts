import { decode, encode } from "./bytes";
import { ApiError, call } from "./lib";

export const supported = () => typeof PublicKeyCredential === "function";

/** Les navigateurs disent la même chose, sans plus de détail, pour un refus, une annulation et un délai dépassé. */
async function ask<T>(action: () => Promise<T>): Promise<T> {
  try {
    return await action();
  } catch (e) {
    if (e instanceof DOMException) throw new ApiError(0, "DEVICE", e.name === "InvalidStateError" ? "Cet appareil a déjà une clé pour ce compte." : "L'appareil n'a pas confirmé. Réessayez, ou choisissez un autre moyen.");
    throw e;
  }
}

export async function signInWithPasskey() {
  const o = await call<{ challenge: string; rpId: string; timeout: number }>("POST", "/passkey/options");
  const credential = await ask(() => navigator.credentials.get({ publicKey: { challenge: decode(o.challenge), rpId: o.rpId, timeout: o.timeout, userVerification: "required" } })) as PublicKeyCredential;
  const r = credential.response as AuthenticatorAssertionResponse;
  await call("POST", "/passkey/login", { challenge: o.challenge, id: credential.id, clientData: encode(r.clientDataJSON), authenticatorData: encode(r.authenticatorData), signature: encode(r.signature) });
}

interface CreateOptions {
  challenge: string; rp: PublicKeyCredentialRpEntity; user: { id: string; name: string; displayName: string }; pubKeyCredParams: PublicKeyCredentialParameters[];
  excludeCredentials: { type: "public-key"; id: string }[]; authenticatorSelection: AuthenticatorSelectionCriteria; timeout: number;
}

export async function addPasskey(name: string) {
  const o = await call<CreateOptions>("POST", "/account/passkeys/options");
  const credential = await ask(() => navigator.credentials.create({ publicKey: { ...o, challenge: decode(o.challenge), user: { ...o.user, id: decode(o.user.id) }, excludeCredentials: o.excludeCredentials.map((c) => ({ ...c, id: decode(c.id) })) } })) as PublicKeyCredential;
  const r = credential.response as AuthenticatorAttestationResponse;
  await call("POST", "/account/passkeys", { challenge: o.challenge, clientData: encode(r.clientDataJSON), attestation: encode(r.attestationObject), name });
}
