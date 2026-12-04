;; Generate vis-extension.json from a Vis checkout:
;; clojure -X com.blockether.vis.internal.extension.implementation/print-manifest!
;; Add :directory with the package path as an EDN string, and write stdout to vis-extension.json.

(ns vis-optmem.extension
  (:require [vis-optmem.core :as core]))

(defn- init
  "Create a memory when it does not exist. Calling it again changes nothing.

Every other tool also creates a missing memory, so a first ``wake`` or
``note`` works without it. Call it to see where the memory is."
  [opts]
  (core/init opts))

(defn- wake
  "Read a memory: recent memories in full, older periods as summaries.

Read the personal memory at the start of each session. Search the team
memory with memo.recall() instead of reading it. A large memory comes in parts that each fit one print, and each part gives the
call for the next one. When the read needs a summary that is not written
yet, the result has no lines and asks for that summary first."
  [opts]
  (core/wake opts))

(defn- note
  "Save one fact as a new memory, with the date of today.

A saved memory never changes and nothing removes it, so save only facts of
lasting value. Save to ``scope=\"team\"`` only general knowledge that
every person may read. When a memory already says almost the same, the
note is refused with that memory, so the same fact is not saved twice.
A note that seems to hold a secret or has profanity is refused, in every
memory, and so is a note in another language when the memory keeps one.
A note at most 2 bytes too long is cut to the limit. The result can ask
for a summary: save it with memo.nap() before your next action."
  [memory opts]
  (core/note memory opts))

(defn- nap
  "Save a summary that a result asked for, and get the next request.

Without arguments, it shows the next summary that is due. Summaries are
saved in a fixed order, so a block other than the next one is refused.
When another session saved the summary first, that summary stays. A summary
that seems to hold a secret, has profanity or is in another language than the
memory keeps is refused. A summary at most 2 bytes too long is cut to the limit."
  [opts]
  (core/nap opts))

(defn- recall
  "Search the memories with a regular expression, by meaning, or both.

``pattern`` finds the memories that contain its words exactly. It reads
the memories, not the summaries, so it can also find an id or a date.
When the matches do not fit one print, the result keeps the newest ones
and gives the total.

``about`` finds up to 10 related memories, best first, also when they use
other words. The store decides how. The default store ranks memories by
the words that they share with ``about``.

``scope=\"all\"`` searches the personal memory and the team memory
in one call. Each line then starts with its memory, like ``[team]``."
  [opts]
  (core/recall opts))

(defn- zoom
  "Open a summary into its two halves, to see its detail.

Each half is a summary, or the memory itself when the half holds one
memory. Zoom into a half again to go down to single memories."
  [block opts]
  (core/zoom block opts))

(defn- forget
  "Drop a wrong summary and every summary that depends on it.

The memories stay. Later summaries of the same sizes are dropped too, and
memo.nap() then asks for each of them again."
  [block opts]
  (core/forget block opts))

(defn- config
  "Show the sizes of a memory, or change them.

Sizes only choose what wake shows and how long a line can be, so a change
rewrites no memory."
  [opts]
  (core/config opts))

(defn- import-memories
  "Add dated memories from a file, to start a memory from older records.

The dates must not go back in time, also not before the newest memory.
Empty lines are skipped. When one line is wrong, nothing is added."
  [path opts]
  (core/import-memories path opts))

{:vis/extension
 {:name "vis-optmem"
  :version "0.8.1"
  :description "Permanent memory for agents: a personal memory for every session on this machine, and a team memory that agents search and add to. Based on OptMem by Victor Taelin."
  :category :tools
  :alias :memo
  :prompts {:python "Memo decisions. Never edit memory files. Print each result.text and follow it.\nSTART: If session[\"agent\"][\"role\"] == \"subagent\", stop. Do not use memo. Otherwise run print((await memo.wake()).text) before work. Follow Next until awake. Never wake team memory.\nPLAN or choose tools: search first. Example: memo.recall(r\"postgres|migration\", about=\"change a database schema safely\", scope=\"all\").\nNEW lasting fact: Check `callable(getattr(memo, \"note\", None))`. If false, do not save new facts or bypass the limit. Otherwise choose one memory:\n- Personal by default: memo.note(memory) for user facts, preferences, project decisions and results.\n- Team: If a team store is set, use memo.note(memory, scope=\"team\") only for general knowledge that stays useful in other projects and is safe for everyone. Name the technology, problem and fix. Omit local paths and session details.\nWRITE: One fact once, one line of at most 340 bytes. For work, include the task key, the environment, the repository and the short commit SHA (7 characters) when applicable. On a duplicate, save only new information. Use force=True only for a different fact.\nREAD-ONLY: If the store refuses a write as read-only, read or search only. Do not retry or redirect the write.\nSUMMARY due: Run the requested memo.nap call before other work.\nALWAYS: Write in English and in professional language: translate memory, summary, pattern and about. Never save secrets. memo.note and memo.nap refuse a line that looks like a secret or has profanity. Omit the value.\nOther tools: apropos(r\"^memo\\.\")."
            :babashka "Memo decisions. Never edit memory files. Print :text from each result and follow it.
START: If this session is a subagent, do not use memo. Otherwise run (println (:text (memo/wake {}))) before work. Follow Next until awake. Never wake team memory.
PLAN or choose tools: search first. Example: (memo/recall {:pattern \"postgres|migration\" :about \"change a database schema safely\" :scope \"all\"}).
NEW lasting fact: If memo/note is not available, do not save new facts or bypass the limit. Use (memo/note memory {}) for user facts, preferences, project decisions and results.
- Team: If a team store is set, use (memo/note memory {:scope \"team\"}) only for general knowledge that stays useful in other projects and is safe for everyone. Name the technology, problem and fix. Omit local paths and session details.
WRITE: One fact once, one line of at most 340 bytes by default. For work, include the task key, the environment, the repository and the short commit SHA (7 characters) when applicable. On a duplicate, save only new information. Use :force true only for a different fact.
READ-ONLY: If the store refuses a write as read-only, read or search only. Do not retry or redirect the write.
SUMMARY due: Run the requested memo/nap call before other work.
ALWAYS: Write in English and in professional language: translate memory, summary, pattern and about. Never save secrets. memo/note and memo/nap refuse a line that looks like a secret or has profanity. Omit the value."}
  :env ["MEMORY_DIR"
        "MEMORY_STORE"
        "MEMORY_STORE_CONFIG"
        "MEMORY_TEAM_DIR"
        "MEMORY_TEAM_STORE"
        "MEMORY_TEAM_STORE_CONFIG"
        "MEMORY_STORE_TOKEN"
        "MEMORY_LANGUAGE"
        "MEMORY_TEAM_LANGUAGE"]
  :implementations {:python {:entry "extension.py"}}
  :tools [{:id :init
           :fn #'init
           :tag :mutation
           :parameters [{:name :scope
                         :type :string
                         :required false
                         :doc "Which memory: \"personal\" (yours, the default) or \"team\" (shared by every person)."
                         :default "personal"}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: whether the memory is new, and where it is."}
                                 :path {:type "string"
                                        :description "Where the memory is: its folder, or the place of a custom store."}
                                 :memories {:type "integer"
                                            :description "Number of memories."}
                                 :is_new {:type "boolean"
                                          :description "True when this call created the memory."}
                                 :scope {:type "string"
                                         :description "The memory: personal or team."
                                         :enum ["personal" "team"]}}
                    :required ["text" "path" "memories" "is_new" "scope"]}}
          {:id :wake
           :fn #'wake
           :tag :observation
           :parameters [{:name :part
                         :type :integer
                         :required false
                         :doc "Part to read, from 1. Each part fits one print and names the next call."
                         :default 1}
                        {:name :at
                         :type [:integer :null]
                         :required false
                         :doc "Memory count of part 1. Copy it from the Next: call. Leave it out for part 1."
                         :default nil}
                        {:name :scope
                         :type :string
                         :required false
                         :doc "Which memory: \"personal\" (yours, the default) or \"team\" (shared by every person)."
                         :default "personal"}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: the memory lines and the next step."}
                                 :lines {:type "array"
                                         :items {:type "string"}
                                         :description "Memory lines of this part, oldest first. Empty when wake needs a summary first."}
                                 :part {:type "integer"
                                        :description "Number of this part, from 1."}
                                 :parts {:type "integer"
                                         :description "Number of parts. 0 when wake needs a summary first."}
                                 :at {:type "integer"
                                      :description "Number of memories that this read covers. Give it for the next part."}
                                 :is_awake {:type "boolean"
                                            :description "True when the read is complete."}
                                 :request {:anyOf [{:type "object"
                                                    :additionalProperties false
                                                    :properties {:block {:type "string"
                                                                         :description "Block to summarize, both ends included, for example 16-31."}
                                                                 :sources {:type "array"
                                                                           :items {:type "string"}
                                                                           :description "Lines to summarize: the memories, or the summaries of the two halves."}
                                                                 :max_bytes {:type "integer"
                                                                             :description "Longest summary, in UTF-8 bytes."}
                                                                 :remaining {:type "integer"
                                                                             :description "Summaries that are due after this one."}
                                                                 :text {:type "string"
                                                                        :description "The request as instructions, with the call that saves it."}}
                                                    :required ["block"
                                                               "sources"
                                                               "max_bytes"
                                                               "remaining"
                                                               "text"]}
                                                   {:type "null"}]
                                           :description "A summary that is due. When lines is empty, wake needs it first."}
                                 :scope {:type "string"
                                         :description "The memory: personal or team."
                                         :enum ["personal" "team"]}}
                    :required ["text"
                               "lines"
                               "part"
                               "parts"
                               "at"
                               "is_awake"
                               "request"
                               "scope"]}}
          {:id :note
           :fn #'note
           :tag :mutation
           :parameters [{:name :memory
                         :type :string
                         :required true
                         :doc "One fact on one line, at most ENTRY_CHARS bytes (340 by default). It can never change."}
                        {:name :scope
                         :type :string
                         :required false
                         :doc "Which memory: \"personal\" (yours, the default) or \"team\" (shared by every person)."
                         :default "personal"}
                        {:name :force
                         :type :boolean
                         :required false
                         :doc "True saves the note even when a memory says almost the same. Use it only for a different fact."
                         :default false}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: the new id and any summary that is due."}
                                 :id {:type "integer"
                                      :description "Id of the new memory."}
                                 :date {:type "string"
                                        :description "Date of the new memory, as YYYY-MM-DD."}
                                 :memory {:type "string"
                                          :description "The saved memory, without outer whitespace."}
                                 :request {:anyOf [{:type "object"
                                                    :additionalProperties false
                                                    :properties {:block {:type "string"
                                                                         :description "Block to summarize, both ends included, for example 16-31."}
                                                                 :sources {:type "array"
                                                                           :items {:type "string"}
                                                                           :description "Lines to summarize: the memories, or the summaries of the two halves."}
                                                                 :max_bytes {:type "integer"
                                                                             :description "Longest summary, in UTF-8 bytes."}
                                                                 :remaining {:type "integer"
                                                                             :description "Summaries that are due after this one."}
                                                                 :text {:type "string"
                                                                        :description "The request as instructions, with the call that saves it."}}
                                                    :required ["block"
                                                               "sources"
                                                               "max_bytes"
                                                               "remaining"
                                                               "text"]}
                                                   {:type "null"}]
                                           :description "A summary that is due now."}
                                 :scope {:type "string"
                                         :description "The memory: personal or team."
                                         :enum ["personal" "team"]}}
                    :required ["text" "id" "date" "memory" "request" "scope"]}}
          {:id :nap
           :fn #'nap
           :tag :mutation
           :parameters [{:name :block
                         :type [:string :null]
                         :required false
                         :doc "Block that the request names, like \"16-31\". Leave out both arguments to see the next request."
                         :default nil}
                        {:name :summary
                         :type [:string :null]
                         :required false
                         :doc "One line that summarizes the block, from the lines of the request only."
                         :default nil}
                        {:name :scope
                         :type :string
                         :required false
                         :doc "Which memory: \"personal\" (yours, the default) or \"team\" (shared by every person)."
                         :default "personal"}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: the result and the next request."}
                                 :saved {:type ["string" "null"]
                                         :description "Block whose summary this call saved, or None."}
                                 :summary {:type ["string" "null"]
                                           :description "The saved summary, or None."}
                                 :request {:anyOf [{:type "object"
                                                    :additionalProperties false
                                                    :properties {:block {:type "string"
                                                                         :description "Block to summarize, both ends included, for example 16-31."}
                                                                 :sources {:type "array"
                                                                           :items {:type "string"}
                                                                           :description "Lines to summarize: the memories, or the summaries of the two halves."}
                                                                 :max_bytes {:type "integer"
                                                                             :description "Longest summary, in UTF-8 bytes."}
                                                                 :remaining {:type "integer"
                                                                             :description "Summaries that are due after this one."}
                                                                 :text {:type "string"
                                                                        :description "The request as instructions, with the call that saves it."}}
                                                    :required ["block"
                                                               "sources"
                                                               "max_bytes"
                                                               "remaining"
                                                               "text"]}
                                                   {:type "null"}]
                                           :description "The next summary that is due, or None."}
                                 :scope {:type "string"
                                         :description "The memory: personal or team."
                                         :enum ["personal" "team"]}}
                    :required ["text" "saved" "summary" "request" "scope"]}}
          {:id :recall
           :fn #'recall
           :tag :observation
           :parameters [{:name :pattern
                         :type [:string :null]
                         :required false
                         :doc "Regular expression, matched without case against \"#id date text\", like r\"postgres|migration\"."
                         :default nil}
                        {:name :about
                         :type [:string :null]
                         :required false
                         :doc "Plain words about the topic, like \"change a database schema safely\". Finds related memories by meaning."
                         :default nil}
                        {:name :scope
                         :type :string
                         :required false
                         :doc "Which memory to search: \"personal\" (the default), \"team\", or \"all\" for both at once."
                         :default "personal"}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: the matching and the related memories."}
                                 :pattern {:type ["string" "null"]
                                           :description "The regular expression, matched without case, or None."}
                                 :matches {:type "array"
                                           :items {:type "string"}
                                           :description "The newest matching memories that fit one print, oldest first."}
                                 :total {:type "integer"
                                         :description "Number of all matching memories."}
                                 :scope {:type "string"
                                         :description "The memory: personal, team or all."
                                         :enum ["personal" "team" "all"]}
                                 :about {:type ["string" "null"]
                                         :description "The query for related memories, or None."}
                                 :related {:type "array"
                                           :items {:type "string"}
                                           :description "Memories related to about, best first."}}
                    :required ["text"
                               "pattern"
                               "matches"
                               "total"
                               "scope"
                               "about"
                               "related"]}}
          {:id :zoom
           :fn #'zoom
           :tag :observation
           :parameters [{:name :block
                         :type :string
                         :required true
                         :doc "A block of memories, both ends included, like \"16-31\". Copy it from a summary line."}
                        {:name :scope
                         :type :string
                         :required false
                         :doc "Which memory: \"personal\" (yours, the default) or \"team\" (shared by every person)."
                         :default "personal"}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: the two halves."}
                                 :block {:type "string"
                                         :description "The opened block, both ends included."}
                                 :halves {:type "array"
                                          :items {:type "string"}
                                          :description "A summary, or a memory when a half holds one. A half after the newest memory is absent."}
                                 :scope {:type "string"
                                         :description "The memory: personal or team."
                                         :enum ["personal" "team"]}}
                    :required ["text" "block" "halves" "scope"]}}
          {:id :forget
           :fn #'forget
           :tag :mutation
           :parameters [{:name :block
                         :type :string
                         :required true
                         :doc "A block of memories, both ends included, like \"16-31\". Copy it from a summary line."}
                        {:name :scope
                         :type :string
                         :required false
                         :doc "Which memory: \"personal\" (yours, the default) or \"team\" (shared by every person)."
                         :default "personal"}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: the result and the next step."}
                                 :blocks {:type "array"
                                          :items {:type "string"}
                                          :description "Dropped blocks, smallest first."}
                                 :scope {:type "string"
                                         :description "The memory: personal or team."
                                         :enum ["personal" "team"]}}
                    :required ["text" "blocks" "scope"]}}
          {:id :config
           :fn #'config
           :tag :mutation
           :parameters [{:name :changes
                         :type [:object :null]
                         :required false
                         :doc "Size names and new values, like {\"WAKE_LINES\": 128}. None as a value restores the default. Leave it out to only show the sizes."
                         :default nil}
                        {:name :scope
                         :type :string
                         :required false
                         :doc "Which memory: \"personal\" (yours, the default) or \"team\" (shared by every person)."
                         :default "personal"}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: one size on each line."}
                                 :sizes {:type "array"
                                         :items {:type "object"
                                                 :additionalProperties false
                                                 :properties {:name {:type "string"
                                                                     :description "Name in the config file."}
                                                              :value {:type "integer"
                                                                      :description "Value in use."}
                                                              :default {:type "integer"
                                                                        :description "Value when the config file does not set it."}
                                                              :meaning {:type "string"
                                                                        :description "What the size controls."}}
                                                 :required ["name"
                                                            "value"
                                                            "default"
                                                            "meaning"]}
                                         :description "Every size."}
                                 :changed {:type "array"
                                           :items {:type "string"}
                                           :description "Names that this call changed."}
                                 :scope {:type "string"
                                         :description "The memory: personal or team."
                                         :enum ["personal" "team"]}}
                    :required ["text" "sizes" "changed" "scope"]}}
          {:id :import-memories
           :fn #'import-memories
           :tag :mutation
           :parameters [{:name :path
                         :type :string
                         :required true
                         :doc "UTF-8 file with one \"YYYY-MM-DD text\" line for each memory."}
                        {:name :scope
                         :type :string
                         :required false
                         :doc "Which memory: \"personal\" (yours, the default) or \"team\" (shared by every person)."
                         :default "personal"}]
           :result {:type "object"
                    :additionalProperties false
                    :properties {:text {:type "string"
                                        :description "What to read: the new ids and the summaries that are due."}
                                 :first {:type "integer"
                                         :description "Id of the first imported memory."}
                                 :last {:type "integer"
                                        :description "Id of the last imported memory."}
                                 :due {:type "integer"
                                       :description "Number of summaries that are due."}
                                 :scope {:type "string"
                                         :description "The memory: personal or team."
                                         :enum ["personal" "team"]}}
                    :required ["text" "first" "last" "due" "scope"]}}]}}
