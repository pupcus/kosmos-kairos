# -----
# Makefile for kosmos-kairos
#

CLOJURE := clojure

.PHONY: clean deps dev test lint check attach version tag build

clean:
	@rm -rf .cpcache/ target/

deps:
	@${CLOJURE} -X:deps prep

#
# Put your local overrides for this project under an alias in
# ~/.clojure/deps.edn called overrides.
#
dev: deps
	@${CLOJURE} -M:clojure:dev:overrides

test: deps
	@${CLOJURE} -M:clojure:test -m kaocha.runner --config-file kaocha.edn

lint:
	@${CLOJURE} -M:clj-kondo --lint src test

check: lint test

attach: PORT=$(shell cat .nrepl-port)
attach:
	@${CLOJURE} -M:attach --attach localhost:${PORT}

version:
	@next-version --file .version

tag: VERSION:=$(shell cat .version)
tag:
	git tag -a ${VERSION} -m "release/tag version v${VERSION}"

build: deps
	@${CLOJURE} -T:build build/jar
