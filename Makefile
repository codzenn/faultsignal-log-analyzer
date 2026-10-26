ifndef JAVA_HOME
JAVA_HOME := $(shell sh scripts/java-home.sh 2>/dev/null)
endif
export JAVA_HOME
JAVA ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
DOCKER ?= docker
MVN := ./mvnw
JAVA_OPTS ?= -Xms4m -Xmx32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=16m -Xss256k
FILE ?= samples/large_test_logs.txt
CONFIG ?= config/application.yaml

.PHONY: setup build test coverage lint check run demo benchmark docker-build docker-run docker-run-file
setup:
	sh scripts/setup-java.sh
	JAVA_HOME="$$(sh scripts/java-home.sh)" $(MVN) dependency:go-offline
build:
	$(MVN) package -DskipTests
test:
	$(MVN) test
coverage:
	$(MVN) verify
lint:
	$(MVN) checkstyle:check
check:
	$(MVN) verify
run: build
	"$(JAVA)" $(JAVA_OPTS) -jar target/faultsignal.jar analyze --file "$(FILE)" --config "$(CONFIG)"
demo: build
	"$(JAVA)" $(JAVA_OPTS) -jar target/faultsignal.jar analyze --file examples/cascade-failure.log --config "$(CONFIG)"
benchmark: build
	JAVA="$(JAVA)" JAVA_OPTS="$(JAVA_OPTS)" sh scripts/benchmark.sh
docker-build:
	DOCKER="$(DOCKER)" sh scripts/docker-build.sh
docker-run:
	$(DOCKER) run --rm -i faultsignal:latest analyze < "$(FILE)"
docker-run-file:
	DOCKER="$(DOCKER)" sh scripts/docker-file.sh "$(FILE)" "$(CONFIG)"
