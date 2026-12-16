# Apache Lucene Search Engine (TREC Disk 4 & 5)

An ad-hoc search engine built on **Apache Lucene 9.9** for the TREC Disk 4 & 5 news collection (Financial Times, LA Times, FBIS and the Federal Register, about 528k documents). It indexes the collection, runs the 50 TREC topics (401–450), and writes a standard TREC run file that can be scored with `trec_eval`-style metrics.

Built for the CS7IS3 Information Retrieval & Web Search module at Trinity College Dublin.

## Results

Scored on the 25 topics with public relevance judgements (401–425), 1000 documents per topic:

| MAP | P@5 | P@10 | P@20 | nDCG@20 | MRR | R-Prec | Recall@1000 |
|---:|---:|---:|---:|---:|---:|---:|---:|
| **0.4311** | 0.6800 | 0.6440 | 0.5920 | 0.6337 | 0.8125 | 0.4543 | 0.8254 |

## How it works

```
topic ─► QueryBuilder ─► BM25 search ─► RM3 expansion ─► BM25 search
      ─► best-passage re-scoring ─► source prior ─► score regularisation ─► run file
```

**Indexing** (`Indexer`, `TrecDocParser`)
- A tolerant SGML parser handles the four sources' different title tags and the Federal Register's malformed markup. One unreadable file never stops the run.
- Two indexes are built in parallel: a **document index** (with term vectors, for feedback and similarity) and a **passage index** of overlapping 150-word windows.

**Text analysis** (`TrecAnalyzer`, `DialectFilter`)
- StandardTokenizer → possessive removal → lowercase → ASCII folding → **British→American spelling normalisation** → SMART stop list → Porter stemming.
- The dialect filter matters because the Financial Times (~40% of the collection) is British English while the topics are American: without it, "tires" never matches "tyres".
- The analyzer name is stored in the index so search always uses the same pipeline.

**Query construction** (`QueryBuilder`, `TopicParser`)
- Title, description and narrative are weighted separately (1.0 / 0.5 / 0.3).
- Narrative sentences describing *non*-relevant documents are dropped, as are topic boilerplate words ("documents", "relevant", "discuss").
- Sloppy phrase clauses reward title word pairs appearing close together (a simplified Sequential Dependence Model).
- A small extra boost is given to matches in the headline field.

**Ranking** (`Searcher`, `Rm3`, `ScoreRegularizer`)
- **BM25** (k1 = 0.6, b = 0.75); LM-Dirichlet and Jelinek-Mercer are also supported.
- **RM3 pseudo-relevance feedback**: 40 expansion terms from the top 10 documents, interpolated 50/50 with the original query.
- **Best-passage evidence (MaxP)**: each document's score is mixed with the score of its best passage.
- **Source prior**: Federal Register documents are down-weighted (×0.85), since they are over-retrieved for these news-style topics.
- **Score regularisation** (Diaz, 2005): the top 500 scores are smoothed over each document's 10 nearest neighbours by tf-idf cosine similarity, based on the cluster hypothesis.
- Topics run in parallel; ties are broken by DOCNO so runs are reproducible.

## Project structure

```
├── pom.xml                      Maven build (Java 17, Lucene 9.9.2)
├── run-local.sh                 Build → index → search → validate → score
├── topics                       TREC topics 401–450
├── qrels.assignment2.part1      Relevance judgements for topics 401–425 (evaluation only)
├── tools/
│   ├── evaluate.py              Computes MAP, P@k, nDCG@k, MRR, R-Prec, recall
│   └── check_run.py             Validates the run file format
└── src/main/
    ├── java/org/cs7is3/
    │   ├── App.java             CLI entry point (index / search)
    │   ├── TrecDocParser.java   SGML document parser
    │   ├── Indexer.java         Document and passage indexes
    │   ├── TrecAnalyzer.java    Configurable analysis pipeline
    │   ├── DialectFilter.java   British → American spelling filter
    │   ├── TopicParser.java     TREC topic parser
    │   ├── QueryBuilder.java    Weighted query + proximity clauses
    │   ├── Rm3.java             RM3 query expansion
    │   ├── ScoreRegularizer.java  Nearest-neighbour score smoothing
    │   └── Searcher.java        Retrieval pipeline and run-file writer
    └── resources/
        ├── stopwords.txt        SMART stop list
        └── uk2us.txt            British → American spelling pairs
```

## Getting started

**Requirements:** Java 17+, Maven 3.9+, Python 3.

The document collection (TREC Disk 4 & 5, minus the Congressional Record) is licensed by NIST and is **not included**. Place it in a folder named `Assignment Two/` at the repository root (it is git-ignored), or point `DOCS` at it.

Run the full pipeline:

```bash
./run-local.sh                       # build, index, search, check and score
SKIP_INDEX=1 ./run-local.sh          # reuse the existing index, search only
DOCS=/path/to/collection ./run-local.sh
```

Or run the steps by hand:

```bash
mvn clean package
java -jar target/cs7is3-search-1.0.0.jar index  --docs "Assignment Two" --index index
java -jar target/cs7is3-search-1.0.0.jar search --index index --topics topics \
     --output runs/student.run --numDocs 1000
python3 tools/check_run.py runs/student.run --topics topics
python3 tools/evaluate.py qrels.assignment2.part1 runs/student.run
```

## Run file format

One line per retrieved document, up to 1000 per topic:

```
401 Q0 FBIS3-10082 1 12.345600 bm25-rm3-psg-reg
```

Columns: topic number, the literal `Q0`, document DOCNO, rank, score, run tag.

## References

- Robertson & Zaragoza (2009). *The Probabilistic Relevance Framework: BM25 and Beyond.*
- Lavrenko & Croft (2001). *Relevance-Based Language Models.*; Abdul-Jaleel et al. (2004), RM3.
- Callan (1994). *Passage-Level Evidence in Document Retrieval.*
- Metzler & Croft (2005). *A Markov Random Field Model for Term Dependencies.*
- Diaz (2005). *Regularizing Ad Hoc Retrieval Scores.*
