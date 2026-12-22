#!/usr/bin/env bash
# Local build without signing or tests, as in the other iFrugal repositories. Needs JDK 25.
mvn clean install -Dgpg.skip=true -DskipTests=true
