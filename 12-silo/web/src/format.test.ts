import { describe, expect, it } from "vitest";
import { crumbs, extension, lastPart, size, uploadKey } from "./format";

describe("écriture", () => {
  it("écrit les tailles", () => expect([0, 1, 1023, 1024, 1536, 1048575, 1048576, 5 * 1024 ** 4].map(size).map((s) => s.replace(/\s/g, " "))).toEqual(["0 octet", "1 octet", "1023 octets", "1 Kio", "1,5 Kio", "1 020 Kio", "1 Mio", "5 Tio"]));
  it("découpe un chemin en dossiers, même étrange", () => {
    expect(crumbs("a/b/")).toEqual([{ name: "a", prefix: "a/" }, { name: "b", prefix: "a/b/" }]);
    expect(crumbs("a//")).toEqual([{ name: "a", prefix: "a/" }, { name: "(sans nom)", prefix: "a//" }]);
    expect(crumbs("")).toEqual([]);
  });
  it("nomme les objets", () => {
    expect([lastPart("a/b.txt"), lastPart("a/b/"), lastPart("/")]).toEqual(["b.txt", "b", "/"]);
    expect([extension("a/b.JPG"), extension("a.b/c"), extension("x")]).toEqual(["jpg", "", ""]);
    expect(uploadKey("p/", { name: "x", webkitRelativePath: "d/x" })).toBe("p/d/x");
  });
});
