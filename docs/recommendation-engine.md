# Recommendation Engine Architecture & Roadmap

This document outlines the general architecture of a media recommendation system and proposes a practical, incremental
implementation for Amony using its existing PostgreSQL and Apache Solr stack.

## 1. General Architecture of a Recommendation System

Most recommendation engines—from small applications to large-scale platforms—follow a three-stage pipeline:

1. **Collect events** (user interactions and feedback)
2. **Build a profile or model** (extracting features and affinities)
3. **Serve recommendations** (candidate generation, scoring, and ranking)

While large platforms use distributed data processing tools (Hadoop, Spark, Flink) to handle millions of events per
second, the underlying algorithms do not require big-data infrastructure. At Amony's scale, PostgreSQL and Apache Solr
can handle all three stages directly.

### Stage 1: Signal Collection (Events)

To understand what a user likes, the system collects two types of signals:

- **Explicit feedback:** High-confidence actions taken deliberately by a user, such as adding an item to a collection,
  tagging a file, or favoriting/starring media.
- **Implicit feedback:** Passive behavioral signals, such as opening an image or watching a video.
  - Raw view counts can be noisy. **Dwell time and completion rate** (e.g., watching >50% of a video vs. closing it
    after 2 seconds) provide a much stronger positive signal.

### Stage 2: Building a Profile (Modeling)

There are three primary paradigms for turning raw events and media metadata into recommendations:

1. **Content-Based Filtering** _(Ideal for single-user or small-group media servers)_
   - **Concept:** Recommend media with attributes similar to items the user has interacted with in the past.
   - **Mechanism:** Extract features from media items (tags, directory paths, collections, video duration, title
     keywords). A user's profile is a weighted aggregation of those features based on their interaction history,
     weighted with **time decay** so recent interests outweigh older ones.

2. **Collaborative Filtering** _(Ideal for platforms with many active users)_
   - **Concept:** "Users who liked $A$ and $B$ also liked $C$."
   - **Mechanism:** Build an interaction matrix (`Users × Items` or `Collections × Items`) to find co-occurrence
     patterns. It does not require item metadata, only overlapping interaction histories across users or collections.

3. **Vector Embeddings / Semantic Similarity** _(Modern ML approach)_
   - **Concept:** Represent every image, video, and user profile as a fixed-length vector (e.g., 512 floats) where
     semantically or visually similar items are close together in vector space.
   - **Mechanism:** During media indexing, pass images or video thumbnails through a pre-trained vision model (such as
     CLIP) to produce an embedding vector. Recommendations are served via $k$-nearest-neighbor (KNN) similarity queries.

### Stage 3: Serving Recommendations

Serving is typically divided into two steps:

1. **Candidate Generation:** Quickly filter the full catalog down to a smaller set of plausible candidates (via a Solr
   or SQL query), excluding items the user has recently viewed.
2. **Scoring & Ranking:** Order candidates by relevance score while blending in a small degree of randomness or
   diversity so recommendations do not become repetitive.

---

## 2. Proposed Implementation in Amony

Amony already contains the core infrastructure needed to build a recommendation engine without adding external data
pipelines:

- **PostgreSQL** stores `resources`, `tags`, `resource_tags`, and `collections` (`collection_resources`).
- **Apache Solr** indexes `tags_ss`, `path_text_ci`, `title_s`, `resource_type_s`, `duration_i`, and supports seeded
  random sorting (`random_<seed>`).
- **`ResourceProcessor`** executes background media processing tasks.

### Phase 1: Record Interaction Events in PostgreSQL

Introduce an append-only table to record user interactions with media resources:

```sql
CREATE TABLE user_resource_interactions (
    id          BIGSERIAL PRIMARY KEY,
    user_id     VARCHAR(64)      NOT NULL,
    bucket_id   VARCHAR(64)      NOT NULL,
    resource_id VARCHAR(64)      NOT NULL,
    event_type  VARCHAR(32)      NOT NULL, -- e.g. 'view', 'watch_complete', 'favorite'
    weight      DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    created_at  TIMESTAMPTZ      NOT NULL DEFAULT now()
);
```

- When a user opens a media item or watches a video past a threshold (e.g., 5 seconds or 50% of its duration), the
  frontend sends a lightweight request to record the event.
- Existing actions—such as adding a resource to a collection or tagging a resource—can also be recorded or queried as
  high-weight positive signals.

### Phase 2: Item-to-Item Recommendations ("More Like This")

Before building a full user profile, item-to-item recommendations can be shown when viewing an individual resource:

- **Collection Co-membership:** Query PostgreSQL for other resources that appear in the same collections
  (`collection_resources`) as the active resource.
- **Solr Boosted Query / MoreLikeThis:** Query Solr for resources sharing the same `tags_ss` or parent directory in
  `path_text_ci`.
  - Solr's default BM25/TF-IDF scoring naturally weights **rare tags higher than common tags**, meaning two items
    sharing a specific, uncommon tag rank higher than items sharing a broad tag applied to thousands of files.

### Phase 3: Personalized "For You" Feed (User Profile → Solr Query)

A user's tag affinity profile can be computed on the fly (or cached briefly) using a SQL query with exponential time
decay:

```sql
SELECT rt.tag_id,
       t.label,
       SUM(i.weight * EXP(-EXTRACT(EPOCH FROM (now() - i.created_at)) / 604800.0)) AS score
FROM user_resource_interactions i
JOIN resource_tags rt
  ON i.bucket_id = rt.bucket_id
 AND i.resource_id = rt.resource_id
JOIN tags t
  ON rt.tag_id = t.id
WHERE i.user_id = $1
GROUP BY rt.tag_id, t.label
ORDER BY score DESC
LIMIT 15;
```

_(The `EXP(...)` decay factor applies a 7-day time scale so recent interactions carry more weight than older ones.)_

Once the top tags and scores are retrieved:

1. **Construct a boosted Solr query:**
   ```text
   tags_ss:("nature"^4.2 OR "timelapse"^2.8 OR "drone"^1.5) AND -id:(recently_viewed_1 OR recently_viewed_2)
   ```
   Solr scores and ranks matching media across the index in milliseconds according to the user's weighted tag profile.
2. **Blend with exploration:** To ensure untagged or newly added media can still be discovered, blend the results (for
   example, 80% from the profile-boosted query and 20% from a seeded random or recently added query).

### Phase 4 (Future): Visual Similarity for Untagged Media

In personal media libraries, many files lack manual tags. To support recommendations for untagged files:

- During thumbnail extraction in `ResourceProcessor`, run a lightweight local vision model (such as **CLIP** via ONNX
  Runtime or a local sidecar service) on the generated thumbnail to produce a visual embedding vector.
- Store the vector in PostgreSQL using **`pgvector`** or in Apache Solr using **`DenseVectorField`** (KNN search).
- Use vector similarity to power both "Visually Similar" item recommendations and user profile vectors (by averaging the
  vectors of a user's recently viewed media).
