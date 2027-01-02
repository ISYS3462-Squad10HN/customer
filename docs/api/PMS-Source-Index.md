# PMS source index

Where the PMS documents behind the Customer Portal design are kept, and which copy to trust. Originally checked on 23 December 2026 for [#202](https://github.com/ISYS3462-Squad10HN/customer/issues/202); refreshed on 2 January 2027 (ICT) against the [current PMS comparison](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract). This is a source inventory, not an adoption record.

Being listed here does not approve a document. Every PMS contract part is still **Proposed**. [Partner acceptance](M2-Partner-Acceptance.md) tracks what each side has agreed.

## Which copy to use

| Source | Pinned at | Status |
|---|---|---|
| [Shared PMS contract](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract), in Squad 9's `pms-master` | `3c319374` | **Canonical upstream comparison.** Proposed, parts 1 to 5; not a new CP adoption pin |
| [Our copy](pms-contract/00-index.md) | Upstream [`feeb30d87`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract) | Milestone 1 baseline, parts 1 to 3. Kept unchanged for the record. Do not build from it: upstream has since replaced its payment rules and added parts 4 and 5 |
| [Squad 10 proposal](https://github.com/ISYS3462-Squad10HN/api-contract/blob/4beeeb84f9c3352a911ed49d1da56c140acf6eae/API%20contracts/pms/squad10-proposal.md), in API Contract | `4beeeb8` | Working draft 0.5, 1 December 2026. It predates the upstream payment change, so do not build from it. Private repository |
| Local [Customer/Provider AsyncAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/6fe856fe348dadb75f037b813569ce67f9e2c34e/API%20contracts/customer-provider.asyncapi.yaml) and [CP browser OpenAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/6fe856fe348dadb75f037b813569ce67f9e2c34e/API%20contracts/customer-portal.openapi.yaml), in API Contract | `6fe856fe` | Latest comparison only, distinct from shared PMS and the earlier `4beeeb8` snapshot. Private repository. The [API guide](README.md) and [partner acceptance matrix](M2-Partner-Acceptance.md) record operation-specific adoption |

All four files in our copy are byte-identical to upstream at `feeb30d87`; nothing in `pms-contract/` changed. The Squad 10 working proposal is also byte-identical at the earlier `4beeeb8` and current API comparison `6fe856fe`.

## Contract parts upstream

| Part | Last changed | Status |
|---|---|---|
| [Part 1: Search](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract/01-search-operations.md) | `101aacbe` | Proposed, draft 0.2 |
| [Part 2: Booking](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract/02-booking-operations.md) | `9862f9f` | Proposed, draft 0.1 |
| [Part 3: Provider Portal](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract/03-provider-portal-operations.md) | `5078cfbc` | Proposed, draft 0.1 |
| [Part 4: Payment](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract/04-payment-operations.md) | `d87ebb4` | Proposed, draft 0.1 |
| [Part 5: Ratings](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract/05-rating-operations.md) | `1295341` | Proposed, draft 0.1 |

## Comparison with the 23 December source snapshot

Compared all six contract-directory blobs against the [previous `0ebe479c` snapshot](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/pms-contract). The index and Parts 2, 4 and 5 are byte-identical. Two proposed parts have changed:

| Upstream change | CP consequence and remaining decision |
|---|---|
| [PMS #25](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/25), Part 1 | Clarifies search scoring/order/snapshots and reserves `UNKNOWN_CITY` for search, not provider/room detail. CP's [#513](https://github.com/ISYS3462-Squad10HN/customer/pull/513) already covers the scoped withdrawn-detail error change in source. The other search clarifications and actual partner acceptance remain on their own reviewed scope; this inventory adopts none of them. |
| [PMS #29](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/29), Part 3 | Adds listing-withdrawal validation and message-envelope checks to the proposed `INVALID_LISTING` behavior. This is a Provider/PMS publication boundary; the upstream document still records outstanding Squad 10/Squad 4 confirmation. No CP booking, payment, access or deployment change follows from listing it. |

Parts 2 and 4 remain the unchanged owner-collected booking/payment comparison. The quote identifier, exact registered HTTPS origins, owner sandbox and normal browser contract are separate decisions under [#203](https://github.com/ISYS3462-Squad10HN/customer/issues/203) and [#76](https://github.com/ISYS3462-Squad10HN/customer/issues/76).

## PMS messages

Squad 9 published these messages as one numbered series, [`external-systems`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems), in 31 files numbered 03 to 32. Number 30 has two files, which is why 30 numbers give 31 messages. It is the only such series we found, and it probably matches the roughly 30 notes in #202. Squad 9 has not confirmed that, and we have not compared any source attachments. The state is the one written in each file. Many replies are still marked `draft`, so use the contract parts for the rules, not these messages.

The current comparison has the same 45 `external-systems` file paths and Git blobs as `0ebe479c`: **31 numbered message files with 31 distinct blobs**, 13 index files and one catalogue (01). No numbered message was added or removed; the two files numbered 30 remain distinct. Replies/drafts that repeat an earlier question are marked in the table rather than counted as an independent confirmed agreement. Message 02 is still not present. This accounts for the published tree, not the separately expected private attachments or the missing original questionnaire; only Squad 9 and the relevant authors can confirm completeness or authorize another import. The links below intentionally retain the already-reviewed `0ebe479c` source pin because those files are unchanged.

| No. | Subject | State | Result |
|---|---|---|---|
| [01](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/01-pp-kafka-message-catalog.md) | Squad 9's internal Provider Portal Kafka catalogue | approved | Present, but not a message and not a shared contract. Its text says some parts still await approval |
| 02 | PMS questionnaire for Squad 4, named in 03 as `02-squad-4-pms-questionnaire.md` | unknown | Unavailable: not found in the published history we checked |
| [03](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-1-squad-4-joins-pms/answers/03-squad-4-answers.md) | Squad 4 answers the PMS questionnaire | not stated | Present |
| [04](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-1-squad-4-joins-pms/questions/04-squad-4-questions.md) | To Squad 4: joining the shared PMS | sent | Present |
| [05](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-1-squad-4-joins-pms/questions/05-squad-4-questions.md) | To Squad 4: joining the shared PMS | draft | Present: a draft of 04 with Squad 4's reply added |
| [06](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/questions/06-squad-4-questions.md) | To Squad 4: payment link flow | sent | Present |
| [07](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/answers/07-squad-4-answers.md) | Squad 4 answers 05 and 06 | draft | Present |
| [08](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/questions/08-team-18-questions.md) | To Team 18: paying for Squad 4 rooms by link | sent | Present |
| [09](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/questions/09-team-19-questions.md) | To Team 19: payment link and ratings | sent | Present |
| [10](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/questions/10-team-20-questions.md) | To Team 20: Squad 4 scope and early withdrawal | sent | Present |
| [11](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/questions/11-squad-4-questions.md) | To Squad 4: reply to 07 | sent | Present |
| [12](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/answers/12-squad-4-answers.md) | Squad 4 answers 11 | draft | Present |
| [13](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/answers/13-team-20-answers.md) | Team 20 answers 10 | draft | Present: repeats 10 and adds Team 20's answers |
| [14](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/answers/14-team-18-answers.md) | Team 18 answers 08 | draft | Present |
| [15](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-2-payment-link-flow/answers/15-team-19-answers.md) | Team 19 answers 09 | draft | Present |
| [16](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-3-owner-collected-decision/questions/16-team-18-questions.md) | To Team 18: reply to 14 | sent | Present |
| [17](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-3-owner-collected-decision/questions/17-team-19-questions.md) | To Team 19: reply to 15 | sent | Present |
| [18](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-3-owner-collected-decision/questions/18-team-20-questions.md) | To Team 20: effect of `OWNER_COLLECTED` | sent | Present |
| [19](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-3-owner-collected-decision/questions/19-squad-4-questions.md) | To Squad 4: reply to 12 | sent | Present |
| [20](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-3-owner-collected-decision/answers/20-team-18-answers.md) | Team 18 answers 16 | draft | Present |
| [21](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-3-owner-collected-decision/answers/21-team-19-answers.md) | Team 19 answers 17 | draft | Present |
| [22](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-3-owner-collected-decision/answers/22-team-20-answers.md) | Team 20 answers 18 | draft | Present: repeats 18 and adds Team 20's answers |
| [23](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-3-owner-collected-decision/answers/23-squad-4-answers.md) | Squad 4 answers 19 | draft | Present |
| [24](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/questions/24-team-18-questions.md) | To Team 18: reply to 20 | draft | Present |
| [25](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/questions/25-team-19-questions.md) | To Team 19: reply to 21 | draft | Present |
| [26](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/questions/26-team-20-questions.md) | To Team 20: owner tasks and new `orderId` | draft | Present |
| [27](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/questions/27-squad-4-questions.md) | To Squad 4: reply to 23 | draft | Present |
| [28](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/answers/28-team-18-answers.md) | Team 18 answers 24 | draft | Present |
| [29](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/answers/29-team-19-pms-answer.md) | Team 19 answers 25 | draft | Present |
| [30 (part 2)](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/answers/30-team20-answer-pt2.md) | To Team 20 and Squad 4: when an owner refund is `FAILED` | draft | Present: one of two different messages numbered 30 |
| [30](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/answers/30-team20-answers.md) | To Team 20: additions to 26 | draft | Present: one of two different messages numbered 30 |
| [31](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/answers/31-team-18-ratings-to-team-19.md) | Team 18 to Team 19: ratings | draft | Present |
| [32](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/external-systems/phase-4-payment-contract-details/answers/32-team-19-ratings-answer.md) | Team 19 answers 31 | received | Present |

## What stays out

- **The messages are linked, not copied.** They belong to Squad 9, `pms-master` has no licence file, and a copy would go out of date. Nothing is proposed for import.
- **Private sources are named, not quoted.** This repository is public and API Contract is private, so its links open only for members.
- **Message 02 is not linked or summarised.** We know it only from its file name and the answers in 03, so its text is unverified. Ask Squad 9 for it.
- **Private chat messages are excluded** unless their authors agree to publish them. None were used for this index.

## Updating this index

When we review a newer `pms-master` commit, update the pins and the date here. Leave `pms-contract/` unchanged. Adopting a newer contract is a separate, reviewed change under [#98](https://github.com/ISYS3462-Squad10HN/customer/issues/98).
