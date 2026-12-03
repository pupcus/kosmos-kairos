(ns build
  (:require [clojure.tools.build.api :as b]
            [clojure.string :as str]
            [clojure.java.io :as io]))

(def lib 'kosmos/kosmos-kairos)
(def class-dir "target/classes")

(defn read-version []
  (let [version (str/trim (slurp ".version"))]
    (when (str/blank? version)
      (throw (ex-info "Empty version file" {:file ".version"})))
    version))

(defn jar [_]
  (let [version  (read-version)
        jar-file (format "target/%s-%s.jar" (name lib) version)
        src-dirs (cond-> ["src"]
                   (.isDirectory (io/file "resources")) (conj "resources"))]

    (b/delete {:path "target"})

    (b/copy-dir {:src-dirs src-dirs
                 :target-dir class-dir})

    (b/jar {:class-dir class-dir
            :jar-file jar-file})

    (println "Built:" jar-file)

    {:lib lib
     :version version
     :jar-file jar-file}))
