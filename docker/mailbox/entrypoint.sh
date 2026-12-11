#!/usr/bin/env bash
#
# SPDX-FileCopyrightText: 2025 Zextras <https://www.zextras.com>
#
# SPDX-License-Identifier: AGPL-3.0-only
#

localconfig_path="${LOCALCONFIG_PATH}"

sed -i -e "s#LDAP_URL#${LDAP_URL}#g" "${localconfig_path}"
sed -i -e "s/LDAP_ROOT_PASSWORD/${LDAP_ROOT_PASSWORD}/g" "${localconfig_path}"
sed -i -e "s/LDAP_ADMIN_PASSWORD/${LDAP_ADMIN_PASSWORD}/g" "${localconfig_path}"
sed -i -e "s/MARIADB_ROOT_PASSWORD/${MARIADB_ROOT_PASSWORD}/g" "${localconfig_path}"
sed -i -e "s/MARIADB_URL/${MARIADB_URL}/g" "${localconfig_path}"
sed -i -e "s/MARIADB_PORT/${MARIADB_PORT}/g" "${localconfig_path}"
sed -i -e "s/SERVER_HOSTNAME/${HOSTNAME}/g" "${localconfig_path}"
sed -i -e "s#CARBONIO_FILES_SERVICE_URL#${CARBONIO_FILES_SERVICE_URL}#g" "${localconfig_path}"
sed -i -e "s#CARBONIO_PREVIEW_SERVICE_URL#${CARBONIO_PREVIEW_SERVICE_URL}#g" "${localconfig_path}"
sed -i -e "s#CARBONIO_MAILBOX_INTERNAL_API_HOST#${CARBONIO_MAILBOX_INTERNAL_API_HOST}#g" "${localconfig_path}"
sed -i -e "s#CARBONIO_MAILBOX_INTERNAL_API_PORT#${CARBONIO_MAILBOX_INTERNAL_API_PORT}#g" "${localconfig_path}"
sed -i -e "s#CARBONIO_AUTHZ_API_HOST#${CARBONIO_AUTHZ_API_HOST}#g" "${localconfig_path}"
sed -i -e "s#CARBONIO_AUTHZ_API_PORT#${CARBONIO_AUTHZ_API_PORT}#g" "${localconfig_path}"

SERVER_EXISTS=$(/usr/bin/zmprov -l gs "${HOSTNAME}" 2>&1)
if [[ $SERVER_EXISTS == *"account.NO_SUCH_SERVER"* ]]; then
  echo "Creating server ${HOSTNAME}"
  /usr/bin/zmprov -l cs "${HOSTNAME}" zimbraServiceInstalled mailbox \
                                      zimbraServiceEnabled mailbox \
                                      zimbraServiceEnabled service \
                                      zimbraReverseProxyLookupTarget TRUE
  echo "Server ${HOSTNAME} created"
fi
keystore=/opt/zextras/mailboxd/etc/keystore
certificate=$(mktemp)
rm -f "${keystore}"
keytool -genkeypair -alias mykey -keyalg RSA -keysize 2048 -validity 3650 \
  -dname "CN=${HOSTNAME}" -ext "SAN=dns:${HOSTNAME},dns:localhost" \
  -keystore "${keystore}" -storepass teststore1 -keypass testkey1 -noprompt
keytool -exportcert -alias mykey -keystore "${keystore}" -storepass teststore1 -rfc -file "${certificate}"
keytool -delete -cacerts -alias carbonio-server -storepass changeit >/dev/null 2>&1 || true
keytool -importcert -cacerts -alias carbonio-server -file "${certificate}" -storepass changeit -noprompt
rm -f "${certificate}"

JAVA_OPTS="-Dfile.encoding=UTF-8 -server \
                         -Dhttps.protocols=TLSv1.2,TLSv1.3 \
                         -Djdk.tls.client.protocols=TLSv1.2,TLSv1.3 \
                         -Djava.awt.headless=true -Djava.net.preferIPv4Stack=true \
                         -Dsun.net.inetaddr.ttl=60 -Dorg.apache.jasper.compiler.disablejsr199=true \
                         -XX:+UseG1GC -XX:SoftRefLRUPolicyMSPerMB=1 -XX:+UnlockExperimentalVMOptions \
                         -XX:G1NewSizePercent=15 -XX:G1MaxNewSizePercent=45 -XX:-OmitStackTraceInFastThrow \
                         -Djava.security.egd=file:/dev/./urandom \
                         --enable-preview --enable-native-access=ALL-UNNAMED \
                         --add-opens java.base/java.lang=ALL-UNNAMED \
                         ${MAILBOXD_JAVA_OPTS} -Djava.io.tmpdir=/opt/zextras/mailboxd/work \
                         -Dzimbra.config=${localconfig_path} \
                         -Dlog4j.configurationFile=/opt/zextras/conf/log4j.properties \
                         -cp /opt/zextras/mailbox/jars/mailbox.jar:/opt/zextras/mailbox/jars/*${MAILBOX_EXTRA_CLASSPATH:+:${MAILBOX_EXTRA_CLASSPATH}}"

exec java ${JAVA_OPTS} \
  -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005 \
  "${MAILBOX_MAIN_CLASS:-com.zextras.mailbox.Mailbox}"
