(ns vis-optmem.file-store
  (:refer-clojure :exclude [count])
  (:require [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [vis-optmem.search :as search]
            [vis-optmem.text :as text])
  (:import [java.io FileNotFoundException RandomAccessFile FileOutputStream]
           [java.nio.charset CharacterCodingException]))

(def sizes
  [{:name "WAKE_LINES" :default 96 :meaning "lines that wake shows: the reading budget"}
   {:name "ENTRY_CHARS" :default 340 :meaning "longest memory or summary, in bytes"}
   {:name "PART_CHARS" :default 20000 :meaning "largest part of one output, in bytes"}
   {:name "PART_LINES" :default 500 :meaning "largest part of one output, in lines"}])
(def size-names (mapv :name sizes))
(def defaults (into {} (map (juxt :name :default)) sizes))
(defn pretty [p]
  (let [p (fs/path p), home (fs/path (System/getProperty "user.home"))]
    (cond (= p home) "~"
          (fs/starts-with? p home) (str "~/" (str/replace (str (fs/relativize home p)) "\\" "/"))
          :else (str p))))

(defn parse-size [name value where]
  (let [s (text/trim (str value)), n (when (re-matches #"[0-9]+" s) (bigint s))
        prefix (if (seq where) (str where ": ") "")]
    (when-not (and n (pos? n))
      (text/fail (str prefix name " must be a positive whole number, not " (text/repr s) ".")))
    (when (and (= name "ENTRY_CHARS") (> n 344))
      (text/fail (str prefix "ENTRY_CHARS is at most 344: each memory must fit one fixed-width record.")))
    (if (<= n Long/MAX_VALUE) (long n) n)))

;; Java FileLock uses fcntl record locks on UNIX, not flock(2). This fixed script
;; holds the Python FileStore lock until the worker closes its input or exits.
(def ^:private flock-script
  (str "use Fcntl qw(LOCK_EX); "
       "open my $lock, '>>', $ARGV[0] or exit 1; flock($lock, LOCK_EX) or exit 1; "
       "$| = 1; print \"locked\n\"; 1 while <STDIN>;"))

(defn- with-flock [path f]
  (let [perl (or (fs/which "perl")
                 (text/fail "Cannot lock the OptMem store: install Perl with flock support and put perl on PATH."))
        builder (ProcessBuilder. ^java.util.List [(str perl) "-e" flock-script "--" (str path)])
        _ (doto (.environment builder) (.remove "PERL5OPT") (.remove "PERL5LIB") (.remove "PERLLIB"))
        child (try (.start builder)
                   (catch java.io.IOException _ (text/fail "Cannot start Perl to lock the OptMem store.")))]
    (try
      (with-open [_lease (.getOutputStream child)
                  signal (io/reader (.getInputStream child) :encoding "UTF-8")]
        (when-not (= "locked" (.readLine signal))
          (text/fail (str "Cannot lock the OptMem store at " (pretty path) ".")))
        (f))
      (finally
        (when (.isAlive child) (.destroyForcibly child))
        (.waitFor child)))))

(def ^:private windows-write-lock (Object.))

(defn- windows-lease [channel]
  (let [start (System/nanoTime)]
    (loop []
      (if-let [lease (.tryLock channel 0 1 false)]
        lease
        (do (when (> (- (System/nanoTime) start) 30000000000)
              (text/fail "Cannot lock the OptMem store: timed out waiting for .lock."))
            (Thread/sleep 50)
            (recur))))))

(defn locked [folder f]
  (let [path (fs/path folder ".lock")]
    (if (str/starts-with? (System/getProperty "os.name") "Windows")
      ;; Both msvcrt.locking and Windows FileLock lock the same first byte.
      (locking windows-write-lock
        (with-open [handle (RandomAccessFile. (fs/file path) "rw")
                    _lease (windows-lease (.getChannel handle))]
          (f)))
      (with-flock path f))))

(def ^:private log-width 384)
(def ^:private tree-width 352)
(def ^:private old-log-width 320)
(def ^:private old-tree-width 288)
(defn- log-path [dir] (fs/path dir "LOG.txt"))
(defn- level-path [dir size] (fs/path dir "TREE" (str size)))
(defn- paths [dir]
  (cons [(log-path dir) log-width old-log-width]
        (for [file (sort (fs/list-dir (fs/path dir "TREE")))
              :when (and (fs/regular-file? file) (re-matches #"[0-9]+" (str (fs/file-name file))))]
          [file tree-width old-tree-width])))

(defn- width [^RandomAccessFile handle wide old]
  (let [pos (.getFilePointer handle)]
    (try (.seek handle (dec old)) (if (= 10 (.read handle)) old wide)
         (finally (.seek handle pos)))))

(defn- record-count [path wide old]
  (try (with-open [f (RandomAccessFile. (fs/file path) "r")]
         (quot (.length f) (width f wide old)))
       (catch FileNotFoundException e (if (fs/exists? path) (throw e) 0))))

(defn- widen! [dir]
  (doseq [[path wide old] (paths dir)]
    (let [input (fs/file path), temp (fs/path (str path ".wide"))]
      (when (with-open [f (RandomAccessFile. input "r")]
              (when (= old (width f wide old))
                (let [record (byte-array old), pad (text/utf8 (apply str (repeat (- wide old) " ")))]
                  (with-open [out (FileOutputStream. (fs/file temp))]
                    (dotimes [_ (quot (.length f) old)]
                      (.readFully f record)
                      (.write out record 0 (dec old))
                      (.write out pad)
                      (.write out 10))
                    (.force (.getChannel out) true)))
                true))
        (fs/move temp path {:replace-existing true :atomic-move true})))))

(defn- old-records? [dir]
  (some (fn [[path wide old]]
          (try (with-open [f (RandomAccessFile. (fs/file path) "r")] (= old (width f wide old)))
               (catch FileNotFoundException e (if (fs/exists? path) (throw e) false))))
        (paths dir)))

(defn prepare! [dir]
  (fs/create-dirs (fs/path dir "TREE"))
  (with-open [_ (io/output-stream (fs/file (log-path dir)) :append true)])
  (when (old-records? dir)
    (locked dir #(widen! dir))))

(defn- write-config! [dir overrides]
  (let [temp (fs/path dir "config.tmp")]
    (spit (fs/file temp)
          (str "# Sizes of this memory. A line that starts with # uses the default.\n"
               "# Change them with memo.config() in Vis, or with `memo config NAME=VALUE`.\n\n"
               (apply str (for [{:keys [name default meaning]} sizes]
                            (str (when-not (contains? overrides name) "# ") name " = "
                                 (get overrides name default) "  # " meaning "\n"))))
          :encoding "UTF-8")
    (fs/move temp (fs/path dir "config") {:replace-existing true :atomic-move true})))

(defn create! [dir]
  (let [new? (not (fs/directory? dir))]
    (fs/create-dirs dir)
    (prepare! dir)
    (when-not (fs/exists? (fs/path dir "config"))
      (locked dir #(when-not (fs/exists? (fs/path dir "config")) (write-config! dir {}))))
    new?))

(defn- overrides [dir]
  (let [path (fs/path dir "config")]
    (if (fs/exists? path)
      (reduce (fn [found [i raw]]
                (let [line (text/trim (first (str/split raw #"#" 2)))]
                  (if-let [[_ name value] (re-matches #"([^=]*)=(.*)" line)]
                    (let [name (text/upper (text/trim name)), where (str (pretty path) " line " (inc i))]
                      (when-not (contains? defaults name)
                        (text/fail (str where ": " name " is not a size. Remove the line, or use one of " (str/join ", " size-names) ".")))
                      (assoc found name (parse-size name value where)))
                    found)))
              {} (map-indexed vector (str/split-lines (text/decode (fs/read-all-bytes path)))))
      {})))

(defn- count [dir] (record-count (log-path dir) log-width old-log-width))
(defn- level-count [dir size] (record-count (level-path dir size) tree-width old-tree-width))

(defn- read-entry [^RandomAccessFile handle w]
  (let [data (byte-array w)]
    (.readFully handle data)
    (let [[head date line] (str/split (text/rtrim (text/decode data)) #" " 3)]
      {"id" (parse-long (subs head 1)) "date" date "text" (or line "")})))

(defn- entries [dir lo hi]
  (with-open [f (RandomAccessFile. (fs/file (log-path dir)) "r")]
    (let [w (width f log-width old-log-width), limit (min hi (quot (.length f) w))]
      (.seek f (* lo w))
      (mapv (fn [_] (read-entry f w)) (range lo limit)))))

(defn- scan [dir f]
  (with-open [handle (RandomAccessFile. (fs/file (log-path dir)) "r")]
    (let [w (width handle log-width old-log-width), n (quot (.length handle) w)]
      (f (eduction (map (fn [_] (read-entry handle w))) (range n))))))

(defn- record [s width]
  (let [data (text/utf8 s), n (alength data)]
    (when (>= n width)
      (text/fail (str "Too long: " n " bytes. One record holds " (dec width) ".")))
    (let [out (byte-array width (byte 32))]
      (System/arraycopy data 0 out 0 n)
      (aset-byte out (dec width) (byte 10))
      out)))

(defn- truncate! [path n]
  (with-open [file (RandomAccessFile. (fs/file path) "rw")] (.setLength file n)))

(defn- drop-partial! [path width]
  (when (fs/exists? path)
    (let [n (fs/size path)]
      (when (pos? (mod n width)) (truncate! path (- n (mod n width)))))))

(defn- append-records! [path records]
  (with-open [out (FileOutputStream. (fs/file path) true)]
    (doseq [data records] (.write out ^bytes data))
    (.force (.getChannel out) true)))

(defn- append! [dir items]
  (drop-partial! (log-path dir) log-width)
  (let [first (count dir)
        records (mapv (fn [i [date s]] (record (str "#" (+ i first) " " date " " s) log-width))
                      (range) items)]
    (append-records! (log-path dir) records)
    first))

(defn- summary [dir lo hi]
  (let [size (- hi lo), path (level-path dir size)]
    (try (with-open [f (RandomAccessFile. (fs/file path) "r")]
           (let [w (width f tree-width old-tree-width), pos (* (quot lo size) w)]
             (when (< pos (.length f))
               (let [data (byte-array (min w (- (.length f) pos)))]
                 (.seek f pos)
                 (try (.readFully f data)
                      (not-empty (text/rtrim (text/decode data)))
                      (catch java.io.EOFException _ nil)
                      (catch CharacterCodingException _ (text/damaged lo hi)))))))
         (catch FileNotFoundException e (when (fs/exists? path) (throw e))))))

(defn- summary! [dir lo hi s]
  (let [size (- hi lo), path (level-path dir size), data (record s tree-width)]
    (locked dir
            (fn []
              (widen! dir)
              (drop-partial! path tree-width)
              (when (= (level-count dir size) (quot lo size))
                (append-records! path [data])
                true)))))

(defn- levels [min-size total]
  (take-while #(<= % total) (iterate #(*' 2 %) min-size)))

(defn- drop-summaries! [dir lo hi]
  (locked dir
          (fn []
            (widen! dir)
            (reduce (fn [out size]
                      (let [keep (quot lo size), have (level-count dir size)]
                        (if (> have keep)
                          (do (truncate! (level-path dir size) (* keep tree-width))
                              (into out (map (fn [k] [(* k size) (* (inc k) size)])) (range keep have)))
                          out)))
                    [] (levels (- hi lo) (count dir))))))

(defn- due [dir total limit]
  (let [blocks (for [size (levels 2 total), k (range (level-count dir size) (quot total size))]
                 [(* k size) (* (inc k) size)])]
    (vec (if limit (take (max 1 limit) blocks) blocks))))

(defn- due-count [dir total]
  (reduce + (map #(max 0 (- (quot total %) (level-count dir %))) (levels 2 total))))

(defn operation [dir op {:strs [lo hi size total limit query text date force newest items pattern] :as args}]
  (case op
    "exists" (fs/directory? dir)
    "create" (create! dir)
    "overrides" (overrides dir)
    "write_overrides" (locked dir #(write-config! dir (args "overrides")))
    "count" (count dir)
    "entries" (entries dir lo hi)
    "append" (locked dir #(do (widen! dir) (append! dir items)))
    "level_count" (level-count dir size)
    "summary" (summary dir lo hi)
    "put_summary" (boolean (summary! dir lo hi text))
    "drop_summaries" (drop-summaries! dir lo hi)
    "due" (due dir total limit)
    "due_count" (due-count dir total)
    "search" (scan dir #(search/related % query limit))
    "duplicate" (scan dir #(search/duplicate % text))
    "note" (locked dir #(if-let [entry (when-not force (scan dir (fn [rows] (search/duplicate rows text))))]
                          [entry false]
                          (do (widen! dir)
                              [{"id" (append! dir [[date text]]) "date" date "text" text} true])))
    "matches" (scan dir #(search/matches % pattern newest))))
