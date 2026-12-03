(ns vis-optmem.core
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [vis-optmem.file-store :as files]
            [vis-optmem.guard :as guard]
            [vis-optmem.search :as search]
            [vis-optmem.store :as store]
            [vis-optmem.text :as text :refer [block-name fail plural]])
  (:import [java.nio.charset CharacterCodingException]
           [java.time LocalDate]
           [java.time.format DateTimeParseException]))

(def ^:private print-budget 8000)

(defn- call [scope tool positional opts]
  (let [opts (cond-> opts (not= scope store/personal) (assoc :scope scope))]
    (str "(memo/" tool (apply str (map #(str " " (pr-str %)) positional)) " " (pr-str opts) ")")))

(defn- request [s sizes total scope]
  (when-let [[lo hi] (store/next-block s total)]
    (let [remaining (dec (store/due-count s total)), middle (quot (+ lo hi) 2)
          sources (if (<= (- hi lo) 16)
                    (mapv search/entry-line (store/entries s lo hi))
                    (mapv (fn [[a b]]
                            (str "#" (block-name a b) " " (or (store/summary s a b) (text/damaged a b))))
                          [[lo middle] [middle hi]]))
          block (block-name lo hi), limit (sizes "ENTRY_CHARS")
          lines (concat [(str "Summarize memories #" block " in one line of at most " limit " bytes.")
                         "Keep what has lasting effect and drop the rest. Use only facts from these lines." ""]
                        (map #(str "  " %) sources) [""]
                        (when (pos? remaining) [(str (plural remaining "more summary is" "more summaries are") " due after this one.")])
                        [(str "Next: " (call scope "nap" [] {:block block :summary "<your line>"}))])]
      {:block block :sources sources :max-bytes limit :remaining remaining :text (str/join "\n" lines)})))

(defn init [{:keys [scope] :or {scope store/personal}}]
  (let [s (store/select-store scope), new? (store/invoke s "create"), _ (store/current-sizes s)
        n (store/invoke s "count"), place (:location s)]
    {:text (if new?
             (str "Created " place ": " (if (= scope store/personal)
                                          "one memory for every session on this machine."
                                          "one team memory who reaches it."))
             (str "Found " place ": " (plural n "memory" "memories") "."))
     :path (if (= :file (:kind s)) (str (:path s)) place) :memories n :is-new new? :scope scope}))

(defn- tile [total alpha]
  (letfn [(visit [lo hi]
            (let [w (- hi lo)]
              (cond (>= lo total) []
                    (or (= w 1) (and (<= hi total) (<= w (* alpha (- total lo))))) [[lo hi]]
                    :else (let [m (+ lo (quot w 2))]
                            (into (visit lo m) (visit m hi))))))]
    (visit 0 (first (drop-while #(< % total) (iterate #(*' 2 %) 1))))))

(defn- cover [total budget]
  (if (<= total budget)
    (mapv (fn [n] [n (inc n)]) (range total))
    (let [high (loop [lo 0.0, hi 1.0, left 60]
                 (if (zero? left) hi
                     (let [a (/ (+ lo hi) 2)]
                       (if (> (count (tile total a)) budget) (recur a hi (dec left)) (recur lo a (dec left))))))]
      (loop [blocks (tile total high)]
        (if (>= (count blocks) budget) blocks
            (if-let [i (last (keep-indexed (fn [i [lo hi]] (when (> (- hi lo) 1) i)) blocks))]
              (let [[lo hi] (blocks i), mid (quot (+ lo hi) 2)]
                (recur (into (conj (subvec blocks 0 i) [lo mid] [mid hi]) (subvec blocks (inc i)))))
              blocks))))))

(defn- paginate [lines max-lines max-bytes]
  (loop [lines (seq lines), pages [], page [], bytes 0]
    (if-let [line (first lines)]
      (let [size (inc (text/bytes-count line))]
        (if (and (seq page) (or (>= (count page) max-lines) (> (+ bytes size) max-bytes)))
          (recur lines (conj pages page) [] 0)
          (recur (next lines) pages (conj page line) (+ bytes size))))
      (cond-> pages (seq page) (conj page)))))

(defn- wake-lines [s sizes total scope]
  (reduce (fn [lines [lo hi]]
            (if (= 1 (- hi lo))
              (conj lines (search/entry-line (store/entry s lo)))
              (if-let [summary (store/summary s lo hi)]
                (conj lines (str "#" (block-name lo hi) " " summary))
                (if-let [req (request s sizes total scope)]
                  (reduced {:block (block-name lo hi) :request req})
                  (conj lines (str "#" (block-name lo hi) " " (or (store/summary s lo hi) (text/damaged lo hi))))))))
          [] (cover total (sizes "WAKE_LINES"))))

(defn wake [{:keys [part at scope] :or {part 1 scope store/personal}}]
  (let [[s sizes] (store/open-store scope), now (store/invoke s "count"), total (or at now)
        again (call scope "wake" [] {})]
    (when (< part 1) (fail (str "part starts at 1. Call " again " for the first part.")))
    (when-not (<= 0 total now)
      (fail (str "at=" at ", but the memory holds " (plural now "memory" "memories") ". Call " again " without :at.")))
    (if (zero? total)
      {:text (str "No memories yet. Save the first one with " (call scope "note" ["<one line>"] {}) ".\nYou are awake.")
       :lines [] :part 1 :parts 1 :at 0 :is-awake true :request nil :scope scope}
      (let [lines (wake-lines s sizes total scope)]
        (if (map? lines)
          (let [{:keys [block request]} lines]
            {:text (str "Cannot read the memory yet: it needs the summary of #" block ", which is not written.\nWrite the "
                        (plural (inc (:remaining request)) "summary" "summaries") " that are due, one at a time. Then call "
                        again " again.\n\n" (:text request))
             :lines [] :part part :parts 0 :at total :is-awake false :request request :scope scope})
          (let [pages (paginate lines (sizes "PART_LINES") (min print-budget (sizes "PART_CHARS"))), n (count pages)]
            (when (> part n) (fail (str "No part " part ": the memory has " (plural n "part" "parts") ". Call " again ".")))
            (let [shown (pages (dec part)), awake? (= part n), req (when awake? (request s sizes total scope))
                  out (concat (when (> n 1) [(str "Your memory, part " part " of " n ", oldest first (" (plural total "memory" "memories") ").")])
                              shown
                              (if awake? (cond-> ["You are awake."] req (into ["" (:text req)]))
                                  [(str "Not awake yet. Next: " (call scope "wake" [] {:part (inc part) :at total}))]))]
              {:text (str/join "\n" out) :lines shown :part part :parts n :at total
               :is-awake awake? :request req :scope scope})))))))

(defn note [memory {:keys [scope force] :or {scope store/personal force false}}]
  (let [[s sizes] (store/open-store scope), limit (sizes "ENTRY_CHARS")
        [line cut] (text/fit-line memory limit "memory")
        _ (guard/check! (text/trim memory) "memory" (store/language scope))
        date (str (LocalDate/now)), [entry new?] (store/invoke s "note" {"date" date "text" line "force" force})
        id (entry "id")]
    (when-not new?
      (fail (str "Not saved: this memory already says it:\n" (search/entry-line entry) "\n"
                 "Memories never change, so do not save the same fact again. "
                 "If your fact adds something, save only what is new. If it is a different fact, call "
                 (call scope "note" ["<your line>"] {:force true}) ".")))
    (let [req (when (= scope store/personal) (request s sizes (inc id) scope))]
      {:text (str "Saved as #" id (if (= scope store/personal) "." " in the team memory.")
                  (when (pos? cut) (str " It was " (plural cut "byte" "bytes") " too long, so it was cut to " limit " bytes: " line))
                  (when req (str "\n\n" (:text req))))
       :id id :date date :memory line :request req :scope scope})))

(defn- save-summary [s sizes total scope block summary]
  (when block
    (let [[lo hi] (text/parse-block block), name (block-name lo hi), due (store/next-block s total)]
      (cond (nil? due) nil
            (not= due [lo hi])
            (if (store/summary s lo hi)
              [(str "#" name " is already saved.")]
              (fail (str "Wrong block: " block ". Summaries are written in order, and the next is "
                         (apply block-name due) ". Call " (call scope "nap" [] {}) " to see it.")))
            :else (let [[line cut] (text/fit-line summary (sizes "ENTRY_CHARS") "summary")]
                    (guard/check! (text/trim summary) "summary" (store/language scope))
                    (if (store/invoke s "put_summary" {"lo" lo "hi" hi "text" line})
                      [(if (pos? cut) (str "#" name " saved, cut by " (plural cut "byte" "bytes") " to the limit: " line)
                           (str "#" name " saved.")) name line]
                      [(str "#" name " changed meanwhile: another session saved or dropped it.")]))))))

(defn nap [{:keys [block summary scope] :or {scope store/personal}}]
  (when (not= (nil? block) (nil? summary))
    (fail (str "Give both block and summary, or neither. Call " (call scope "nap" [] {}) " to see the block that is due.")))
  (let [[s sizes] (store/open-store scope), total (store/invoke s "count")
        [notice saved summary] (save-summary s sizes total scope block summary)
        req (request s sizes total scope)]
    {:text (str (when notice (str notice (if req "\n\n" "\n")))
                (if req (:text req) "Nothing left to summarize."))
     :saved saved :summary summary :request req :scope scope}))

(defn- scopes [scope]
  (cond (= scope store/all) (cond-> [store/personal] (store/team-set?) (conj store/team))
        (#{store/personal store/team} scope) [scope]
        :else (fail (str "scope=" (text/repr scope) " is not a memory. Use 'personal', 'team' or 'all'."))))

(defn- budget-tail [lines budget]
  (loop [lines (rseq lines), out (), n 0]
    (if-let [line (first lines)]
      (let [n (+ n 1 (text/bytes-count line))]
        (if (> n budget) (vec out) (recur (next lines) (conj out line) n)))
      (vec out))))

(defn- regex-matches [opened label pattern limit]
  (let [newest (inc (quot (max 0 limit) 16)), results (map-indexed
                                                       (fn [order [name s]]
                                                         (let [[n entries] (store/invoke s "matches" {"pattern" pattern "newest" newest})]
                                                           [n (for [e entries] [(e "date") (e "id") order (label name e)])])) opened)]
    [(reduce + (map first results))
     (budget-tail (mapv peek (sort (mapcat second results))) limit)]))

(defn recall [{:keys [pattern about scope] :or {scope store/personal}}]
  (when (and (nil? pattern) (nil? about))
    (fail "Give pattern (a regular expression), about (plain words), or both, like (memo/recall {:pattern \"uv|poetry\" :about \"Python packaging\"})."))
  (when (some? pattern) (search/regex pattern))
  (when (and about (empty? (text/trim about))) (fail "about is empty. Write what the memories are about."))
  (let [names (scopes scope), label (fn [name e] (str (when (= scope store/all) (str "[" name "] ")) (search/entry-line e)))
        _ (when about (doseq [name names] (guard/check! about "search text" (store/language name))))
        opened (mapv (fn [name] (into [name] (store/open-store name))) names)
        limit (apply min print-budget (map #(get (peek %) "PART_CHARS") opened))
        query (some-> about text/trim)
        ranked (when about (mapv (fn [[name s]] (mapv #(label name %) (store/invoke s "search" {"query" query "limit" 10}))) opened))
        related (vec (take 10 (for [rank (range 10), group ranked, :let [line (get group rank)], :when line] line)))
        limit (if about (- limit 100 (reduce + (map #(inc (text/bytes-count %)) related))) limit)
        [total matches] (if pattern (regex-matches opened label pattern limit) [0 []])
        out (cond-> [] (and (= scope store/all) (= 1 (count names)))
                    (into ["Only the personal memory: no team memory is set." ""]))
        out (if pattern
              (if (zero? total) (conj out "No match.")
                  (let [n (plural total "match" "matches")]
                    (conj (into out matches)
                          (if (< (count matches) total) (str "Newest " (count matches) " of " n ". Use a narrower pattern.") (str n ".")))))
              out)
        out (if about
              (let [out (cond-> out (seq (peek out)) (conj "")), q (text/repr query)]
                (if (empty? related) (conj out (str "Nothing related to " q "."))
                    (into (conj out (str "Related to " q ", best first:"))
                          (or (seq (remove (set matches) related)) ["(all of them are above)"]))))
              out)]
    {:text (str/join "\n" out) :pattern pattern :matches matches :total total :scope scope :about about :related related}))

(defn zoom [block {:keys [scope] :or {scope store/personal}}]
  (let [[s _] (store/open-store scope), [lo hi] (text/parse-block block), n (store/invoke s "count"), block (block-name lo hi)]
    (when (>= lo n) (fail (str "#" block " starts after the newest memory: the memory holds " (plural n "memory" "memories") ".")))
    (let [m (quot (+ lo hi) 2), halves (vec (for [[a b] [[lo m] [m hi]] :when (< a n)]
                                              (if (= 1 (- b a)) (search/entry-line (store/entry s a))
                                                  (str "#" (block-name a b) " " (or (store/summary s a b) "(no summary yet)")))))]
      {:text (str/join "\n" halves) :block block :halves halves :scope scope})))

(defn forget [block {:keys [scope] :or {scope store/personal}}]
  (let [[s _] (store/open-store scope), [lo hi] (text/parse-block block)
        dropped (mapv #(apply block-name %) (store/invoke s "drop_summaries" {"lo" lo "hi" hi})), n (count dropped)]
    (when (zero? n)
      (fail (str "No summary at #" (block-name lo hi) ". Copy a block from a summary line of " (call scope "wake" [] {}) ".")))
    {:text (str "Dropped " (plural n "summary" "summaries") ", from #" (first dropped) " up. Call "
                (call scope "nap" [] {}) " to write " (if (= n 1) "it" "them") " again.")
     :blocks dropped :scope scope}))

(defn config [{:keys [changes scope] :or {scope store/personal}}]
  (let [[s _] (store/open-store scope)
        [overrides changed] (reduce (fn [[overrides changed] [name value]]
                                      (let [name (if (keyword? name) (clojure.core/name name) (str name))
                                            key (text/upper (text/trim name))]
                                        (when-not (contains? files/defaults key)
                                          (fail (str name " is not a size. Use one of " (str/join ", " files/size-names) ".")))
                                        [(if (nil? value) (dissoc overrides key) (assoc overrides key (files/parse-size key value "")))
                                         (conj changed key)]))
                                    [(store/invoke s "overrides") []] changes)
        _ (when (seq changed) (store/invoke s "write_overrides" {"overrides" overrides}))
        sizes (mapv (fn [{:keys [name default] :as size}] (assoc size :value (get overrides name default))) files/sizes)]
    {:text (str/join "\n" (for [{:keys [name value default meaning]} sizes]
                            (str (format "%-12s %-7s %s" name value meaning)
                                 (when (contains? overrides name) (str " (default " default ")")))))
     :sizes sizes :changed changed :scope scope}))

(defn- import-items [lines last-date limit scope]
  (second
   (reduce (fn [[previous items] [i raw]]
             (if (empty? (text/trim raw)) [previous items]
                 (let [[date value] (str/split raw #" " 2), value (text/trim (or value "")), size (text/bytes-count value)
                       prefix (str "Line " (inc i) ": ")]
                   (when-not (re-matches #"[0-9]{4}-[0-9]{2}-[0-9]{2}" date)
                     (fail (str prefix "expected 'YYYY-MM-DD text', got: " raw)))
                   (let [invalid (str prefix date " is not a real date.")]
                     (try (when (< (.getYear (LocalDate/parse date)) 1) (fail invalid))
                          (catch DateTimeParseException _ (fail invalid))))
                   (when (neg? (compare date previous))
                     (fail (str prefix date " is earlier than " previous ", the date before it. "
                                "Sort the lines by date. New lines cannot go before the newest memory.")))
                   (when (empty? value) (fail (str prefix "there is no text after the date.")))
                   (when (> size limit) (fail (str prefix size " bytes, and the limit is " limit ".")))
                   (when-let [reason (guard/problem value "memory" (store/language scope))]
                     (fail (str prefix reason " Nothing was imported.")))
                   [date (conj items [date value])])))
           [last-date []] (map-indexed vector lines))))

(defn import-memories [path {:keys [scope] :or {scope store/personal}}]
  (let [[s sizes] (store/open-store scope), source (store/absolute-path path)
        lines (try (str/split (text/decode (fs/read-all-bytes source)) #"\r\n|\n|\r")
                   (catch CharacterCodingException _
                     (fail (str (files/pretty source) " is not UTF-8 text. Convert it, then import again."))))
        n (store/invoke s "count"), last-date (if (pos? n) (get (store/entry s (dec n)) "date") "0000-00-00")
        items (import-items lines last-date (sizes "ENTRY_CHARS") scope)]
    (when (empty? items) (fail (str (files/pretty source) " has no memories.")))
    (let [first (store/invoke s "append" {"items" items}), last (+ first (dec (count items))), due (store/due-count s (store/invoke s "count"))]
      {:text (str "Imported " (plural (count items) "memory" "memories") ", #" first " to #" last "."
                  (when (and (pos? due) (= scope store/personal))
                    (str "\n" (plural due "summary is" "summaries are") " due. Call " (call scope "nap" [] {})
                         " to write " (if (= due 1) "it" "them") ".")))
       :first first :last last :due due :scope scope})))
