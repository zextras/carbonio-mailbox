// SPDX-FileCopyrightText: 2022 Synacor, Inc.
// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

/*
 * Created on Oct 23, 2005
 */

package com.zimbra.cs.service;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.zip.GZIPInputStream;

import javax.servlet.http.HttpServletResponse;
import org.apache.hc.client5.http.utils.DateUtils;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.message.StatusLine;
import org.apache.hc.core5.net.URIBuilder;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.client5.http.auth.AuthCache;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.CredentialsStore;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.classic.HttpClient;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.client5.http.impl.auth.BasicAuthCache;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.impl.auth.BasicScheme;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Strings;
import com.google.common.io.Closeables;
import com.zimbra.common.calendar.ZCalendar.ZCalendarBuilder;
import com.zimbra.common.calendar.ZCalendar.ZVCalendar;
import com.zimbra.common.httpclient.HttpClientUtil;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.mime.ContentType;
import com.zimbra.common.mime.MimeConstants;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.StringUtil;
import com.zimbra.common.util.ZimbraHttpConnectionManager;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.httpclient.HttpProxyUtil;
import com.zimbra.cs.ldap.LdapUtil;
import com.zimbra.cs.mailbox.Folder;
import com.zimbra.cs.mailbox.calendar.Invite;
import com.zimbra.cs.util.BuildInfo;
import com.zimbra.cs.util.Zimbra;

public class FeedManager {

    public static final class SubscriptionData<T> {
        private final List<T> items;
        private final long lastDate;
        private final boolean notModified;

        static SubscriptionData<Object> NOT_MODIFIED() {
            return new SubscriptionData<>(new ArrayList<>(0), 0, true);
        }

        SubscriptionData(List<T> items, long ldate)  {
            this(items, ldate, false);
        }

        SubscriptionData(List<T> items, long lastModifiedDate, boolean notModified)  {
            this.items = items;
            this.lastDate = lastModifiedDate;
            this.notModified = notModified;
        }

        public List<T> getItems() {
            return items;
        }

        // returns the timestamp of the most recently modified item, or the last modified time of the feed itself,
        // whichever is more recent
        public long getLastModifiedDate() {
            return lastDate;
        }

        // returns true if the feed has no change since the last sync (HTTP 304 Not Modified response)
        public boolean isNotModified() {
            return notModified;
        }
    }

    private static String getBrowserTag() {
        String tag = " Zimbra/" + BuildInfo.MAJORVERSION + "." + BuildInfo.MINORVERSION + "." + BuildInfo.MICROVERSION;
        return !tag.contains("unknown") ? tag : " Zimbra/8.0";
    }

    public static final int MAX_REDIRECTS = 3;

    public static final String BROWSER_TAG = getBrowserTag();
    public static final String HTTP_USER_AGENT = "Mozilla/5.0 (Macintosh; U; Intel Mac OS X 10.6; en-US; rv:1.9.1.7)" + BROWSER_TAG;
    public static final String HTTP_ACCEPT = "image/gif, image/x-xbitmap, image/jpeg, image/pjpeg, application/x-shockwave-flash, " +
                                             "application/vnd.ms-powerpoint, application/vnd.ms-excel, application/msword, */*";

    public static class RemoteDataInfo {
        public final int statusCode;
        public final int redirects;
        public BufferedInputStream content;
        public final String expectedCharset;
        public final long lastModified;
        private HttpGet getMethod = null;

        public RemoteDataInfo(int statusCode, int redirects,
                BufferedInputStream content, String expectedCharset, long lastModified) {
            this.statusCode = statusCode;
            this.redirects = redirects;
            this.content = content;
            this.expectedCharset = expectedCharset;
            this.lastModified = lastModified;
        }
        public HttpGet getGetMethod() {
            return getMethod;
        }
        public void setGetMethod(HttpGet getMethod) {
            this.getMethod = getMethod;
        }
        public void cleanup() {
            Closeables.closeQuietly(content);
            content = null;
            if (getMethod != null) {
                getMethod.reset();
                getMethod = null;
            }
        }
    }


    /**
     * Determines if a target address falls within the specified subnet.<br>
     * If the prefix has no bit-length, determines direct match with target address.
     * @param targetAddress The address in question
     * @param prefix CIDR notation (first ip and number of relevant bits), or single ip - no wildcards
     * @return True if the address matches or is within subnet range
     */
    protected static boolean isAddressInRange(InetAddress targetAddress, String prefix) {
        ZimbraLog.misc.debug("checking if ip: %s is in range of: %s", targetAddress, prefix);
        // split first ip from bit length
        String [] firstIpAndLength = prefix.split("/");
        // the first ip in the subnet
        InetAddress firstIp;
        // the number of relevant bits in the entire address
        int bitLength;
        try {
            firstIp = InetAddress.getByName(firstIpAndLength[0]);
            // compare direct if no bit length
            if (firstIpAndLength.length < 2) {
                return targetAddress.getHostAddress().equals(firstIp.getHostAddress());
            }
            bitLength = Integer.parseInt(firstIpAndLength[1]);
        } catch (UnknownHostException | NumberFormatException e) {
            ZimbraLog.misc.error("ignoring unparsable ip address prefix: %s", prefix);
            ZimbraLog.misc.debug(e);
            return false;
        }

        // don't compare across ipv4 vs ipv6
        if (!targetAddress.getClass().equals(firstIp.getClass())) {
            ZimbraLog.misc.debug("cannot compare across ipv4 and ipv6 address. target: %s, first ip: %s",
                targetAddress, firstIp);
            return false;
        }

        // determine number of relevant bytes to compare
        // e.g. /116 -> 116/8=14.5 -> 14 -> remaining bits handled below
        // e.g. /30 -> 30/8=3.75 -> 4 -> remaining bits handled below
        // e.g. /24 -> 24/8=3 -> 3
        int maskLength = bitLength / Byte.SIZE;

        // mask on and compare #maskLength bytes we care about
        byte mask = (byte) 0xFF;
        byte [] targetBytes = targetAddress.getAddress();
        byte [] subBytes = firstIp.getAddress();
        for (int i = 0; i < maskLength; i++) {
            if ((targetBytes[i] & mask) != (subBytes[i] & mask)) {
                return false;
            }
        }

        // the number of relevant bits in the last byte of the address
        int doCareLength = bitLength % Byte.SIZE;

        // last byte is only relevant for non-multiples of 8
        // last byte has all bits on except the don't cares specified by bit length
        // e.g. /30 -> 30%8=6 -> 8-6=2 -> last 2 bits are off
        // e.g. /29 -> 29%8=5 -> 8-5=3 -> last 3 bits are off
        if (doCareLength != 0) {
            // set on all bits
            byte lastByteMask = (byte) 0xFF;
            // set off the lowest bits remaining from a full byte
            int dontCareLength = Byte.SIZE - doCareLength;
            lastByteMask <<= dontCareLength;
            return (targetBytes[maskLength] & lastByteMask) == (subBytes[maskLength] & lastByteMask);
        }

        return true;
    }

    /**
     * Returns true if target address is not whitelisted,
     * and is link-local, loopback, or blacklisted.
     * @param url The target
     * @return True if address is blocked for feed manager
     */
    protected static boolean isBlockedFeedAddress(URIBuilder url) {
        InetAddress targetAddress;
        try {
            targetAddress = InetAddress.getByName(url.getHost());
        } catch (UnknownHostException e) {
            ZimbraLog.misc.warn("unable to identify feed manager target url host: %s", url);
            return false;
        }

        String whitelistString = LC.zimbra_feed_manager_whitelist.value();
        List<String> whitelist = new ArrayList<>();
        if (!StringUtil.isNullOrEmpty(whitelistString)) {
            whitelist.addAll(Arrays.asList(whitelistString.trim().split(",")));
        }
        if (whitelist.stream().anyMatch(ip -> isAddressInRange(targetAddress, ip))) {
            return false;
        }

        String blacklistString = LC.zimbra_feed_manager_blacklist.value();
        List<String> blacklist = new ArrayList<>();
        if (!StringUtil.isNullOrEmpty(blacklistString)) {
            blacklist.addAll(Arrays.asList(blacklistString.trim().split(",")));
        }
        return targetAddress.isAnyLocalAddress()
            || targetAddress.isLinkLocalAddress()
            || targetAddress.isLoopbackAddress()
            || blacklist.stream()
                .anyMatch(ip -> isAddressInRange(targetAddress, ip));
    }

    private static RemoteDataInfo retrieveRemoteData(String url, Folder.SyncData fsd)
    throws ServiceException, IOException {
        assert !Strings.isNullOrEmpty(url);

        HttpClientBuilder clientBuilder = ZimbraHttpConnectionManager.getExternalHttpConnMgr().newHttpClient();
        HttpProxyUtil.configureProxy(clientBuilder);

        // cannot set connection timeout because it'll affect all HttpClients associated with the conn mgr.
        // see comments in ZimbraHttpConnectionManager
        // client.setConnectionTimeout(10000);

        HttpGet get = null;
        BufferedInputStream content = null;
        long lastModified = 0;
        String expectedCharset = MimeConstants.P_CHARSET_UTF8;
        int redirects = 0;
        int statusCode = HttpServletResponse.SC_NOT_FOUND;
        try {
            do {
                String lcurl = url.toLowerCase();
                if (lcurl.startsWith("webcal:")) {
                    url = "http:" + url.substring(7);
                } else if (lcurl.startsWith("feed:")) {
                    url = "http:" + url.substring(5);
                } else if (!lcurl.startsWith("http:") && !lcurl.startsWith("https:")) {
                    throw ServiceException.INVALID_REQUEST("url must begin with http: or https:", null);
                }

                // Add AuthCache to the execution context
                HttpClientContext context = HttpClientContext.create();
                URIBuilder httpurl;
                try {
                    httpurl = new  URIBuilder(url);
                } catch (URISyntaxException e1) {
                    throw ServiceException.INVALID_REQUEST("invalid url for feed: " + url, e1);
                }

                // validate target address (also handles followed `location` header addresses)
                if (isBlockedFeedAddress(httpurl)) {
                    ZimbraLog.misc.info(
                        "Feed ip address blocked: %s. See localconfig for comma-separated ip list configuration: "
                        + "zimbra_feed_manager_blacklist, zimbra_feed_manager_whitelist",
                        url);
                    throw ServiceException.INVALID_REQUEST(
                        String.format("Address for feed is blocked: %s. See mailbox logs for details.", url), null);
                }
                // username and password are encoded in the URL as http://user:pass@host/...
                if (url.indexOf('@') != -1) {
                    if (httpurl.getUserInfo() != null) {
                        String user = httpurl.getUserInfo();
                        if (user.indexOf('%') != -1) {
                            try {
                                user = URLDecoder.decode(user, StandardCharsets.UTF_8);
                            } catch (OutOfMemoryError e) {
                                Zimbra.halt("out of memory", e);
                            } catch (Throwable t) { }
                        }
                        int index = user.indexOf(':');
                        String userName = user.substring(0,  index);
                        String password = user.substring(index + 1);


                        CredentialsStore provider = new BasicCredentialsProvider();
                        UsernamePasswordCredentials credentials
                         = new UsernamePasswordCredentials(userName, password.toCharArray());
                        provider.setCredentials(new AuthScope(null, -1), credentials);
                        clientBuilder.setDefaultCredentialsProvider(provider);


                       // Create AuthCache instance
                        AuthCache authCache = new BasicAuthCache();
                        // Generate BASIC scheme object and add it to the local auth cache
                        BasicScheme basicAuth = new BasicScheme();
                        authCache.put(new HttpHost(httpurl.getHost()), basicAuth);

                        // Add AuthCache to the execution context
                        context.setCredentialsProvider(provider);
                        context.setAuthCache(authCache);

                    }
                }

                try {
                    get = new HttpGet(url);
                } catch (OutOfMemoryError e) {
                    Zimbra.halt("out of memory", e);  return null;
                } catch (Throwable t) {
                    ZimbraLog.misc.warnQuietly(String.format("invalid url for feed: %s", url), t);
                    throw ServiceException.INVALID_REQUEST("invalid url for feed: " + url, null);
                }

                DefaultRedirectStrategy redirectStrategy = new DefaultRedirectStrategy();
                clientBuilder.setRedirectStrategy(redirectStrategy);

                get.addHeader("User-Agent", HTTP_USER_AGENT);
                get.addHeader("Accept", HTTP_ACCEPT);
                if (fsd != null && fsd.getLastSyncDate() > 0) {
                    String lastSyncAt = DateUtils.formatDate(new Date(fsd.getLastSyncDate()));
                    get.addHeader("If-Modified-Since", lastSyncAt);
                }

                HttpClient client = clientBuilder.build();
                ClassicHttpResponse response = HttpClientUtil.executeMethod(client, get, context);

                Header locationHeader = response.getFirstHeader("location");
                if (locationHeader != null) {
                    // update our target URL and loop again to do another HTTP GET
                    url = locationHeader.getValue();
                    get.reset();
                } else {
                    statusCode = response.getCode();
                    if (statusCode == HttpServletResponse.SC_OK) {
                        Header contentEncoding = response.getFirstHeader("Content-Encoding");
                        InputStream respInputStream = response.getEntity().getContent();
                        if (contentEncoding != null) {
                            if (contentEncoding.getValue().contains("gzip")) {
                                respInputStream = new GZIPInputStream(respInputStream);
                            }
                        }
                        content = new BufferedInputStream(respInputStream);
                        org.apache.hc.core5.http.ContentType contentType =  response.getEntity().getContentType() != null ? org.apache.hc.core5.http.ContentType.parseLenient(response.getEntity().getContentType()) : org.apache.hc.core5.http.ContentType.DEFAULT_TEXT;
                        if (contentType != null && contentType.getCharset() != null) {
                            expectedCharset = contentType.getCharset().name();
                        }

                        Header lastModHdr = response.getFirstHeader("Last-Modified");
                        if (lastModHdr == null) {
                            lastModHdr = response.getFirstHeader("Date");
                        }
                        if (lastModHdr != null) {
                            Date d = DateUtils.parseDate(lastModHdr.getValue());
                            lastModified = d.getTime();
                        } else {
                            lastModified = System.currentTimeMillis();
                        }
                    } else if (statusCode == HttpServletResponse.SC_NOT_MODIFIED) {
                        ZimbraLog.misc.debug("Remote data at " + url + " not modified since last sync");
                        return new RemoteDataInfo(statusCode, redirects, null, expectedCharset, lastModified);
                    } else {
                        throw ServiceException.RESOURCE_UNREACHABLE(new StatusLine(response).toString(), null);
                    }
                    break;
                }
            } while (++redirects <= MAX_REDIRECTS);
        } catch (ServiceException | IOException ex) {
            if (get != null) {
                get.reset();
            }
            throw ex;
        }
      RemoteDataInfo rdi = new RemoteDataInfo(statusCode, redirects, content, expectedCharset, lastModified);
        rdi.setGetMethod(get);
        return rdi;
    }

    @VisibleForTesting
    protected static SubscriptionData<?> retrieveRemoteDatasource(Account acct, RemoteDataInfo rdi, Folder.SyncData fsd)
    throws ServiceException, IOException {
        StringBuilder charset = new StringBuilder(rdi.expectedCharset);
        switch (getLeadingChar(rdi.content, charset)) {
            case -1:
                throw ServiceException.PARSE_ERROR("empty body in response when fetching remote subscription", null);
            case 'B':  case 'b':
                List<ZVCalendar> icals = ZCalendarBuilder.buildMulti(rdi.content, charset.toString());
                List<Invite> invites = Invite.createFromCalendar(acct, null, icals, true, true, null);
                // handle missing UIDs on remote calendars by generating them as needed
                for (Invite inv : invites) {
                    if (inv.getUid() == null) {
                        inv.setUid(LdapUtil.generateUUID());
                    }
                }
                return new SubscriptionData<>(invites, rdi.lastModified);
            default:
                throw ServiceException.PARSE_ERROR("unrecognized remote content", null);
        }
    }

    public static SubscriptionData<?> retrieveRemoteDatasource(Account acct, String url, Folder.SyncData fsd)
    throws ServiceException {
        assert !Strings.isNullOrEmpty(url);
        RemoteDataInfo rdi = null;
        try {
            rdi = retrieveRemoteData(url, fsd);

            if (rdi.statusCode == HttpServletResponse.SC_NOT_MODIFIED) {
                return SubscriptionData.NOT_MODIFIED();
            }
            if (rdi.redirects > MAX_REDIRECTS) {
                throw ServiceException.TOO_MANY_PROXIES(url);
            }
            return retrieveRemoteDatasource(acct, rdi, fsd);
        } catch (IOException e) {
            throw ServiceException.RESOURCE_UNREACHABLE("IOException: " + e, e);
        } finally {
            if (rdi != null) {
                rdi.cleanup();
            }
        }
    }

    private static int getLeadingChar(BufferedInputStream is, StringBuilder charset) throws IOException {
        is.mark(128);
        // check for any BOMs that would override the specified charset
        int ch = is.read();
        switch (ch) {
            case 0xEF:
                if (is.read() == 0xBB && is.read() == 0xBF) {
                    is.mark(128);
                    ch = is.read();  charset.setLength(0);  charset.append("utf-8");
                }
                break;
            case 0xFE:
                if (is.read() == 0xFF && is.read() == 0x00) {
                    ch = is.read();  charset.setLength(0);  charset.append("utf-16");
                }
                break;
            case 0xFF:
                if (is.read() == 0xFE) {
                    ch = is.read();  charset.setLength(0);  charset.append("utf-16");
                }
                break;
        }
        // skip up to 120 bytes of leading whitespace
        for (int index = 0; index < 120 && (ch == '\0' || Character.isWhitespace(ch)); index++)
            ch = is.read();
        // reset to the original state and return the first non-whtespace character
        is.reset();
        return ch;
    }
}
