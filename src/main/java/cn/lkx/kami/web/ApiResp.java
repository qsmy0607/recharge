package cn.lkx.kami.web;

/** 统一响应信封，前端只需判断 ok 字段。 */
public record ApiResp<T>(boolean ok, T data, String error) {

    public static <T> ApiResp<T> ok(T data) {
        return new ApiResp<>(true, data, null);
    }

    public static <T> ApiResp<T> fail(String error) {
        return new ApiResp<>(false, null, error);
    }
}
