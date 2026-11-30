# Stable Seeded Random Sorting & Pagination in Apache Solr

## The Problem

Amony supports random sorting with a seed (e.g., `sort=random-3f2a`, four lowercase hex digits) so a user can scroll
through a randomized feed page by page (`offset = 0, 20, 40, ...`).

Originally, this used Apache Solr's built-in `solr.RandomSortField` (`random_<seed>`). However, `RandomSortField` has a
fatal flaw for pagination in a multi-user or actively updated system: **any change to the Solr index completely
reshuffles the random order for every seed**.

### Why `solr.RandomSortField` Reshuffles on Every Commit

Inside Solr's `RandomSortField`, the pseudo-random sort value for a document is computed by hashing:

1. The dynamic field name (`"random_" + seed`).
2. The internal Lucene segment offset and segment-local document number (`docId`).
3. **The `DirectoryReader.getVersion()` number** (the index commit version).

Because `DirectoryReader.getVersion()` increments on **every commit**—whether someone uploads a video, deletes a file,
or merely edits a tag on an existing resource—every document receives a brand-new random value after a commit. As a
result, fetching Page 2 after any background index update returns a freshly shuffled permutation, causing duplicate
items from Page 1 to reappear and other items to be skipped.

---

## Decomposing the Solution

To prevent duplicate results when paginating a random query, there are **two distinct issues** to address:

1. **Commit Instability (Global Reshuffle):** Updating metadata (e.g., tags or paths) or committing new segments must
   not change the random order of existing documents.
2. **Offset Shift on New Uploads:** Even when existing documents keep their exact relative order, inserting a brand-new
   document whose random position happens to fall on an earlier page (before the user's current `offset`) shifts all
   subsequent array indices right by 1, causing the last item of Page $N$ to repeat as the first item of Page $N+1$.

---

## 1. Solving Commit Instability: Two Options

In both options, the core principle is the same: **a document's random sort position must be a pure, deterministic
function of `(resource_id, seed)`**, independent of internal Lucene `docId`s and index commit versions.

Because Solr will eventually move from `EmbeddedSolrServer` to a separate container, we evaluate both options with an
external Solr deployment in mind:

| Criterion                    | Option A: Built-in Solr Function Query (Recommended)      | Option B: Custom Solr `FieldType` Plugin JAR                   |
| ---------------------------- | --------------------------------------------------------- | -------------------------------------------------------------- |
| **Container deployment**     | Works on stock, unmodified official `solr` Docker image   | Requires building a custom Solr image with a plugin JAR        |
| **Maintenance**              | Uses standard Solr query syntax (`mod`, `sum`, `product`) | Coupled to internal Lucene/Solr Java comparator APIs           |
| **Schema changes**           | Uses existing `*_i` (`pint` with `docValues="true"`)      | Requires custom `<fieldType>` registration in `managed-schema` |
| **Stability across commits** | 100% deterministic per `(resource_id, seed)`              | 100% deterministic per `(resource_id, seed)`                   |

### Recommendation: Option A (`StableRandomSort` via Built-in Function Queries)

Option A is recommended and implemented in `nl.amony.modules.search.solr.StableRandomSort` because it achieves 100%
commit-stable seeded random ordering using **vanilla Solr**, requiring no custom Solr container image or binary plugins.

#### How `StableRandomSort` Works

1. **Deterministic Document Coordinates at Index Time (`SolrIndexer`):** When indexing a resource, two static integer
   coordinates `(hash_a_i, hash_b_i)` in `[0, 4093)` are derived from `resourceId` using `MurmurHash3` with two
   independent seeds: $$x_a = \text{MurmurHash3}_1(\text{resourceId}) \bmod 4093$$
   $$x_b = \text{MurmurHash3}_2(\text{resourceId}) \bmod 4093$$ Because `*_i` is mapped to `solr.IntPointField` with
   `docValues="true"`, Solr keeps these integers in column-oriented memory (`DocValues`) for fast sorting, and preserves
   them across both full re-inserts (tag updates) and atomic updates (path moves).

2. **2D Affine Permutation at Query Time (`SolrSearchService`):** Given a query `seed`, `StableRandomSort` uses
   `SplitMix64` to derive an invertible $2 \times 2$ matrix $\begin{pmatrix} a_1 & b_1 \\ a_2 & b_2 \end{pmatrix}$ and
   translation vector $\begin{pmatrix} c_1 \\ c_2 \end{pmatrix}$ over the finite field $\mathbb{F}_{4093}$ (where $P =
   4093$ is prime and $a_i, b_i \in [1, 2046]$), and constructs a three-level sort clause:

   ```text
   mod(sum(product(hash_a_i,a1),sum(product(hash_b_i,b1),c1)),4093) desc,
   mod(sum(product(hash_a_i,a2),sum(product(hash_b_i,b2),c2)),4093) desc,
   id desc
   ```

3. **Why $P = 4093$ Guarantees Exact Arithmetic in Solr:** Solr's built-in `product`, `sum`, and `mod` functions
   (`DualFloatFunction`) evaluate using 32-bit IEEE-754 `float`s, which represent all integers up to $2^{24} =
   16,777,216$ with **100% exact integer precision**.
   - With $P = 4093 < 2^{12}$ and multipliers $a_i, b_i \le 2046$, the maximum possible intermediate value before `mod`
     is: $$2046 \times 4092 + 2046 \times 4092 + 4092 = 16,748,556 < 16,777,216 = 2^{24}$$
   - Every intermediate product and sum is an exact integer in 32-bit floating-point arithmetic, avoiding any rounding
     artifacts.
   - Because $\det \begin{pmatrix} a_1 & b_1 \\ a_2 & b_2 \end{pmatrix} \not\equiv 0 \pmod{4093}$ is enforced for all
     seeds, the transformation $(x_a, x_b) \mapsto (y_1, y_2)$ is a true bijection across $4093^2 \approx 16.75\text{M}$
     distinct coordinate buckets, with `id` deterministically breaking any remaining ties.

---

## 2. Solving Offset Shifts When New Media Is Uploaded Mid-Scroll

With `StableRandomSort` in place:

- **Tagging, renaming, or moving files** does not alter any document's `(hash_a_i, hash_b_i)` or `id`, so the random
  order does not change at all.
- **Uploading new files** leaves the relative order of all previously existing documents intact.

To prevent a newly uploaded resource from landing on an earlier page and shifting `offset` pagination by 1 during an
active scroll session, a random sort uses a plain seed in the URL (`s=random-3f2a`) plus an `as_of` ceiling that the web
client keeps in memory and sends only to the API:

1. **Client-side random session (`frontend/src/api`):**
   - Whenever the user clicks **Random**, the frontend picks a random 16-bit `seed`, formats it as four lowercase hex
     digits, and starts a new in-memory session with `asOf = Date.now()`. Only the seed goes into the URL
     (`s=random-<hex>`); `as_of` does not, so the URL stays clean and shareable.
   - Reloading the page starts a new session, which resets the window so newly uploaded resources can appear. While
     scrolling, the same in-memory `as_of` keeps the pages stable.
2. **Backend handling (`SearchRoutes`):**
   - `sort=random-<hex>` selects `SortField.Random(seed)`. A malformed random sort (`random-xyz`, `random-12345`,
     `random-ABCD`, ...) is rejected with a `400` instead of silently falling back to another sort.
   - `as_of` is an API query parameter applied as an upper ceiling on `uploadDateRange.max`
     (`time_added_l:[* TO as_of]`), combined via `math.min` with any explicit upload date filter `u`, and capped to the
     server's `now()` so a future value cannot admit uploads that happen mid-scroll. A value in the past is allowed and
     simply narrows the window.
   - Any resource uploaded _after_ the client's `as_of` is excluded until the session is renewed, making `offset`
     pagination immune to concurrent uploads.

---

## 3. Performance Characteristics & Scaling to 10M+ Documents

### Per-Query Cost ($O(N)$ over Matched Documents)

Neither `solr.RandomSortField` nor `StableRandomSort` can skip matched documents during sorting because every document's
sort value depends dynamically on the seed. Both scan all $N$ documents matching the filter query and maintain a top-$K$
priority queue (`offset + rows`):

- **Primary sort clause (`primary`):** Reads `hash_a_i` and `hash_b_i` from column-oriented `NumericDocValues` (in the
  OS memory-mapped page cache) and performs 2 float multiplications, 2 float additions, and 1 float modulo per matched
  document (~30–50 ns/doc).
- **Secondary and tie-breaker clauses (`secondary`, `id`):** Lucene's `TopFieldCollector` evaluates secondary
  comparators **lazily**. `secondary` is only evaluated when a document enters the top-$K$ heap or ties with the heap
  minimum on `primary` ($\approx \frac{1}{4093} \approx 0.024\%$ of documents), and `id` is only evaluated when both
  `primary` and `secondary` tie ($\approx \frac{1}{4093^2} \approx 1 \text{ in } 16.75\text{M}$).

| Matched Documents ($N$) | `RandomSortField` | `StableRandomSort` | Difference   |
| ----------------------- | ----------------- | ------------------ | ------------ |
| **10,000**              | ~0.05 ms          | ~0.4 ms            | **+0.35 ms** |
| **100,000**             | ~0.5 ms           | ~4 ms              | **+3.5 ms**  |
| **1,000,000**           | ~5 ms             | ~40 ms             | **+35 ms**   |
| **10,000,000**          | ~50 ms            | ~400 ms            | **+350 ms**  |

### Two-Stage Retrieval via Recommendation Filters

For standard deployments (up to ~500,000 items), even completely unfiltered random queries take under 20 ms. For larger
multi-million-item deployments, supplying implicit search filters from the recommendation engine (such as the user's top
tags, collections, or upload windows) lets Lucene's inverted index narrow the candidate set down to a few thousand
documents in 1–3 ms before `StableRandomSort` runs.

### Escape Hatch for 10M+ Unfiltered Documents: Hash-Bucket Windowing

If a deployment ever has 10M+ largely untagged items (e.g., a massive raw photography archive) and needs sub-10 ms
unfiltered random browsing or fast random exploration sampling:

- Because `hash_a_i` ($0..4092$) is indexed as an `IntPointField` (`pint`), Lucene automatically maintains a **BKD tree
  index** on `hash_a_i`.
- `MurmurHash3(resourceId)` distributes documents uniformly across the 4,093 buckets of `hash_a_i`, so each bucket
  contains $\frac{1}{4093}$ of the index (e.g., $\frac{10,000,000}{4093} \approx 2,443$ documents per bucket).
- By adding a filter clause on a seed-selected bucket (or small window of buckets), such as `AND hash_a_i:<bucket>`,
  Lucene resolves the matching ~2,443 documents via the BKD tree in **< 1 ms**, and `StableRandomSort` only evaluates
  and sorts those ~2,443 documents (**< 0.2 ms**) instead of scanning all 10,000,000 documents.
- When paginating past the size of the first bucket, the query simply steps to the next bucket in a deterministic 1D
  permutation $(a \cdot \text{step} + c) \bmod 4093$.
