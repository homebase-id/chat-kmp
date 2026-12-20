#!/usr/bin/env bash
# Prints the runner's memory, swap, free disk and biggest processes every 20 seconds, Java ones by main class.
while true; do
  mem=$(free -m | awk '/Mem:/{m="mem used " $3 "M, available " $7 "M"} /Swap:/{s="swap used " $3 "M"} END{print m ", " s}')
  disk=$(df -m --output=avail / | tail -1 | tr -d ' ')
  top=$(ps -eo rss=,args= --sort=-rss | head -5 | awk '{
    n = $2; sub(".*/", "", n)
    for (i = 3; i <= NF; i++) if ($i ~ /(GradleDaemon|KotlinCompileDaemon|GradleWorkerMain|GradleWrapperMain)$/) { n = $i; sub(".*\\.", "", n); break }
    printf "%s %dM; ", n, $1 / 1024
  }')
  echo "[runner] $mem, disk free ${disk}M, top: $top"
  sleep 20
done
