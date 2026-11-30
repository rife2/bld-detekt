#!/bin/bash

java -cp "examples/lib/.sandbox/bld-detekt/*" dev.detekt.cli.Main --help |\
grep -E "^\s+.*--[a-z-]+" |\
sed -E -e "s/^\s+(-[a-zA-Z]+, )?(--[a-z-]+).*/\2/" \
       -e "/--version/d" -e "/--help/d" |\
sort -u |\
sed -e '$s/$//' > "src/test/resources/detekt-args.txt"