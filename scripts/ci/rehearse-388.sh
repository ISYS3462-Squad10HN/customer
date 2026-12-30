PW='made-up-388-%40:pw'; ENC='made-up-388-%2540%3Apw'; NET=rs389
OLDA="http://registry:$ENC@service-registry:8761/eureka/"; NEWA="http://service-registry:8761/eureka/"
docker network create --internal $NET >/dev/null
docker run -d --name rs389-reg --network $NET --network-alias service-registry -e REGISTRY_PASSWORD="$PW" rehearsal/reg:old >/dev/null
docker run -d --name rs389-curl --network $NET --entrypoint sleep curlimages/curl:8.11.1 3600 >/dev/null
apps(){ docker exec rs389-curl curl -s -m 5 -u "registry:$PW" -H 'Accept: application/json' http://service-registry:8761/eureka/apps/API-GATEWAY | grep -o '"status":"UP"' | head -1; }
gw(){ # label image address separate-password outage
  local e=(); [ -n "$4" ] && e=(-e "EUREKA_AUTH_PASSWORD=$4")
  docker run -d --name rs389-gw --network $NET -e DISCOVERY_ENABLED=true -e EUREKA_DEFAULT_ZONE="$3" "${e[@]}" \
    -e EUREKA_CLIENT_REGISTRY_FETCH_INTERVAL_SECONDS=2 -e EUREKA_INSTANCE_LEASE_RENEWAL_INTERVAL_IN_SECONDS=2 rehearsal/gw:$2 >/dev/null
  local r=no; for i in $(seq 1 30); do [ -n "$(apps)" ] && { r=yes; break; }; [ "$(docker inspect -f '{{.State.Running}}' rs389-gw)" = false ] && break; sleep 2; done
  docker stop -t 2 rs389-reg >/dev/null; sleep 8; docker start rs389-reg >/dev/null
  local back=no; for i in $(seq 1 45); do [ -n "$(apps)" ] && { back=yes; break; }; [ "$(docker inspect -f '{{.State.Running}}' rs389-gw)" = false ] && break; sleep 2; done
  docker logs rs389-gw > /tmp/rs389.log 2>&1
  echo "$1 | registered: $r | again after an outage: $back | log lines about the outage: $(grep -ciE 'refused|UnknownHost|I/O error|resolution' /tmp/rs389.log) | lines with the password: $(grep -c made-up-388 /tmp/rs389.log)"
  case "$1:$r$back" in 1*:yesyes|[2-6]*) ;; *) tail -5 /tmp/rs389.log | grep -v made-up-388; exit 1;; esac
  docker rm -f rs389-gw >/dev/null; docker restart -t 2 rs389-reg >/dev/null; sleep 12
}
sleep 15
gw "1 old image, old address (today)" old "$OLDA" ""
gw "2 new image, old address (image update only)" new "$OLDA" ""
gw "3 new image, new address (new files)" new "$NEWA" "$PW"
gw "4 new image, old address (files back)" new "$OLDA" ""
gw "5 old image, old address (image back)" old "$OLDA" ""
gw "6 old image, new address (wrong order)" old "$NEWA" "$PW"
docker rm -f rs389-reg rs389-curl >/dev/null; docker network rm $NET >/dev/null
