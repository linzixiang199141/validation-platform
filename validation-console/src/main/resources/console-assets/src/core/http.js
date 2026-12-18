import { state } from "./state.js";

/** 同源JSON传输，只负责认证、序列化和错误处理；业务端点在api模块。 */
async function post(path, body) {
  const response = await fetch(path, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: "Bearer " + state.token,
    },
    body: JSON.stringify(body),
  });
  const data = await response.json();
  if (!response.ok) throw Error(data.error || "请求失败 " + response.status);
  return data;
}

export { post };
