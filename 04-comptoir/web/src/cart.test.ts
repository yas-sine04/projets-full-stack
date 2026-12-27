import { describe, expect, it } from "vitest";
import type { Product } from "./api";
import { countItems, emptyCart, parseCart, quantityOf, setQuantity, shortagesOf, totalCents } from "./cart";
import { euros, parseEuros, remaining } from "./format";

const product = (id: number, priceCents: number, stock: number): Product =>
  ({ id, priceCents, stock, name: `P${id}`, category: "", description: "", active: true, version: 0 });

describe("panier", () => {
  it("ajoute, modifie, retire et borne les quantités", () => {
    let cart = setQuantity(emptyCart(), 1, 2);
    cart = setQuantity(cart, 2, 500);
    expect(cart.lines).toEqual([{ productId: 1, quantity: 2 }, { productId: 2, quantity: 99 }]);
    cart = setQuantity(cart, 1, 0);
    expect(quantityOf(cart, 1)).toBe(0);
    expect(countItems(cart)).toBe(99);
  });

  it("change de clé avec le contenu, et seulement alors", () => {
    const cart = setQuantity(emptyCart(), 1, 2);
    expect(setQuantity(cart, 1, 2)).toBe(cart);
    expect(setQuantity(cart, 9, 0)).toBe(cart);
    expect(setQuantity(cart, 1, 3).key).not.toBe(cart.key);
  });

  it("calcule le total et repère les manques", () => {
    const cart = setQuantity(setQuantity(setQuantity(emptyCart(), 1, 2), 2, 5), 3, 1);
    const products = [product(1, 1450, 10), product(2, 180, 3)];
    expect(totalCents(cart, products)).toBe(3800);
    expect(shortagesOf(cart, products)).toEqual([{ productId: 2, available: 3 }, { productId: 3, available: 0 }]);
  });

  it("repart d'un panier vide si l'enregistrement est abîmé", () => {
    const cart = setQuantity(emptyCart(), 1, 2);
    expect(parseCart(JSON.stringify(cart))).toEqual(cart);
    for (const bad of [null, "", "{", "[]", '{"key":"a","lines":[{"productId":1,"quantity":-1}]}', '{"key":"a","lines":[null]}', '{"lines":[]}']) {
      expect(parseCart(bad).lines).toEqual([]);
    }
  });
});

describe("format", () => {
  it("lit et écrit les montants en centimes exacts", () => {
    expect(euros(145000).replace(/\s/g, " ")).toBe("1 450,00 €");
    expect(parseEuros("14,50")).toBe(1450);
    expect(parseEuros(" 19.9 ")).toBe(1990);
    expect(parseEuros("1 200")).toBe(120000);
    expect(parseEuros("1,15")).toBe(115); // 1.15 * 100 vaut 114,99… en virgule flottante
    for (const bad of ["", "abc", "1,234", "-5", "1,2,3"]) expect(parseEuros(bad)).toBeNull();
  });

  it("affiche le temps restant", () => {
    expect(remaining("2026-01-01T00:15:00Z", Date.parse("2026-01-01T00:00:00Z"))).toBe("15 min 00 s");
    expect(remaining("2026-01-01T00:00:09Z", Date.parse("2026-01-01T00:00:00Z"))).toBe("9 s");
    expect(remaining("2026-01-01T00:00:00Z", Date.parse("2026-01-01T00:00:01Z"))).toBeNull();
  });
});
