import { describe as group, expect, it } from "vitest";
import { decode, encode } from "./bytes";
import { describe, device, type Event } from "./words";

group("mots", () => {
  it("nomme les appareils", () => {
    expect(device("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Safari/537.36 Edg/140.0")).toBe("Edge sur Windows");
    expect(device("Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/19.0 Mobile/15E148 Safari/604.1")).toBe("Safari sur iPhone");
    expect(device("Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0")).toBe("Firefox sur Linux");
    expect(device("curl/8")).toBe("Appareil inconnu");
  });
  it("raconte les événements", () => {
    const e: Event = { id: 1, at: 0, kind: "LOGIN", ip: null, agent: null, detail: "pwd otp mfa", person: null, actor: null, client: null };
    expect(describe(e)).toBe("Connexion par mot de passe et code");
    expect(describe({ ...e, kind: "LOGOUT", client: "Journal" })).toBe("Déconnexion depuis Journal");
  });
  it("écrit le base64url", () => {
    const bytes = Uint8Array.from({ length: 256 }, (_, i) => i);
    expect(encode(bytes.buffer)).not.toMatch(/[+/=]/);
    expect(decode(encode(bytes.buffer))).toEqual(bytes);
  });
});
