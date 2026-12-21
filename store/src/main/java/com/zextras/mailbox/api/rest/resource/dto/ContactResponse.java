/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zextras.mailbox.api.rest.resource.dto;

import java.util.Map;

public record ContactResponse(int id, int folderId, String folderPath, Map<String, String> fields) {
}
