/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.qlangtech.tis.e2e.model;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * case.json 反序列化模型（runner 只读）。
 */
public class CaseFile {

    public static final int EVENT_FORMAT_VERSION = 1;

    private final JSONObject raw;

    public CaseFile(JSONObject raw) {
        this.raw = raw;
    }

    public static CaseFile parse(String json) {
        return new CaseFile(com.alibaba.fastjson.JSON.parseObject(json));
    }

    public JSONObject getRaw() {
        return this.raw;
    }

    public String getId() {
        return raw.getJSONObject("meta").getString("id");
    }

    public String getTitle() {
        return raw.getJSONObject("meta").getString("title");
    }

    public String getPipelineName() {
        return raw.getJSONObject("meta").getString("pipelineName");
    }

    /** v2：源端类型（v1 旧 case 返回 null，调用方按需回退） */
    public String getSourceEndType() {
        return meta().getString("sourceEndType");
    }

    /** v2：目标端类型（v1 旧 case 返回 null，调用方按需回退） */
    public String getTargetEndType() {
        return meta().getString("targetEndType");
    }

    /** v2：验证端点声明 {strategy, source{host,port,user,passwordRef,db}, target{...}}，v1 返回 null */
    public JSONObject getVerify() {
        return meta().getJSONObject("verify");
    }

    public String getPasswordRef() {
        String ref = meta().getString("passwordRef");
        return ref != null ? ref : "MYSQL_PWD";
    }

    private JSONObject meta() {
        return raw.getJSONObject("meta");
    }

    public JSONArray getSteps() {
        return raw.getJSONArray("steps");
    }

    public JSONArray getAsserts() {
        return raw.getJSONArray("asserts");
    }

    public JSONObject getStep(String stepName) {
        for (int i = 0; i < raw.getJSONArray("steps").size(); i++) {
            JSONObject s = raw.getJSONArray("steps").getJSONObject(i);
            if (stepName.equals(s.getString("step"))) {
                return s;
            }
        }
        return null;
    }
}
