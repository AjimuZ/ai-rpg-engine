# ADR 0088: A merchant sells what it holds, at prices the pack fixes

- Status: Accepted (25 December 2026). Goods and money are implemented in P17.1-D.2, buying and selling in P17.1-D.3, the
  list of shops in P17.1-D.4 and the shop section of the page in P17.1-D.5. Written, not built and not run
- Extends [ADR 0070](0070-a-campaign-starts-with-the-npcs-of-its-packs.md): a merchant now starts with belongings. Follows
  [ADR 0024](0024-atomic-item-commands-and-source-linked-creation.md): items change hands only through one checked item plan.

## Context

A pack can declare what an NPC trades (P17.1-D.1), but no playthrough gave the NPC anything, so there was nothing to buy. The engine
already moves items between people and keeps their number constant. A shop must not become a second way to make items or money.

## Decision

1. **Goods and money are ordinary items of the merchant.** Campaign creation inserts them as `item_instance` rows of the NPC's
   actor, at revision 0, like the player's own starting items. Nothing is written to the ledger of created items. A save, an export and
   a restore contain the shop without knowing about it.
2. **What is sold out is sold out.** No stock is refilled, and a merchant pays with the money it holds. Buying and selling are
   transfers between two people, so no trade creates or destroys an item or a coin.
3. **The pack fixes the prices.** A price is an item's `value` times the merchant's percentage, divided by the `value` of the money, rounded
   in the merchant's favour. No model, rarity, prose or picture takes part, and a request never carries a price.
4. **A merchant deals at its prices only.** The exchange value for value that everybody else accepts (`TRADE_ITEMS`) is refused by a
   merchant, or it would go around the percentages. A purchase that the player cannot pay and a sale that the merchant cannot pay are
   refused as a whole. At most 32 stacks of money move, the largest first, which bounds the rows one deal writes.
5. **What the compiler could not see is checked when the playthrough is created.** The items of a dependency may turn out to have no
   value or too small a stack. The campaign is then refused as a whole with `CREATION_CONTENT_UNSUPPORTED`, before anything is written.
   Creation and trade read the block with the same code, `MerchantTerms`.
6. **Existing campaigns keep their people as they are.** Their sealed packs cannot contain a merchant, and nothing is added to a
   campaign after its creation.

## Alternatives

- A shop table beside the items. It would need its own rules for saving, exporting and conservation, and an item bought there would be a
  new one, so its picture and history would not follow it.
- Unlimited stock. Every purchase would create an item, and every sale would create money.
- Refusing the pack when it is imported. The import does see the dependencies, but only the kinds of their definitions. Reading their data
  there would make the compiler depend on whole packs.

## Consequences

- A merchant is a normal person of the world: it can be spoken to, follows its schedule, may witness and can have a bond. Away or dead, it
  keeps its goods and trades with nobody.
- Gifts to a merchant stay legal and join its goods.
- A merchant opens at most 288 stacks (32 lines of 8, and 32 of money), and a pack has at most 16 merchants. No measurement of the
  creation time exists.
