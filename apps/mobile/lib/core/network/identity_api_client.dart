import 'package:dio/dio.dart';

import '../../config/app_config.dart';
import 'identity_api_error.dart';

abstract interface class AuthApiClient {
  Future<Map<String, dynamic>> post(
    String path, {
    Object? data,
    Map<String, String>? headers,
  });

  Future<void> postWithoutResponse(
    String path, {
    Object? data,
    Map<String, String>? headers,
  });
}

class IdentityApiClient implements AuthApiClient {
  IdentityApiClient(Dio dio) : _dio = dio;

  factory IdentityApiClient.create() {
    return IdentityApiClient(
      Dio(
        BaseOptions(
          baseUrl: AppConfig.apiBaseUrl,
          connectTimeout: const Duration(seconds: 15),
          sendTimeout: const Duration(seconds: 30),
          receiveTimeout: const Duration(seconds: 30),
          headers: const {'Accept': 'application/json'},
        ),
      ),
    );
  }

  final Dio _dio;

  @override
  Future<Map<String, dynamic>> post(
    String path, {
    Object? data,
    Map<String, String>? headers,
  }) async => (await postWithStatus(path, data: data, headers: headers)).body;

  Future<({int? status, Map<String, dynamic> body})> postWithStatus(
    String path, {
    Object? data,
    Map<String, String>? headers,
    CancelToken? cancelToken,
  }) => _request(
    'POST',
    path,
    data: data,
    headers: headers,
    cancelToken: cancelToken,
  );

  Future<Map<String, dynamic>> get(
    String path, {
    required Map<String, String> headers,
  }) async => (await getWithStatus(path, headers: headers)).body;

  Future<({int? status, Map<String, dynamic> body})> getWithStatus(
    String path, {
    required Map<String, String> headers,
    CancelToken? cancelToken,
  }) => _request('GET', path, headers: headers, cancelToken: cancelToken);

  Future<Map<String, dynamic>> put(
    String path, {
    required Object data,
    required Map<String, String> headers,
  }) async => (await _request('PUT', path, data: data, headers: headers)).body;

  Future<({int? status, Map<String, dynamic> body})> _request(
    String method,
    String path, {
    Object? data,
    required Map<String, String>? headers,
    CancelToken? cancelToken,
  }) async {
    try {
      final response = await _dio.request<dynamic>(
        path,
        cancelToken: cancelToken,
        data: data,
        options: Options(
          method: method,
          headers: headers,
          contentType: method == 'PUT' ? 'application/json' : null,
        ),
      );
      return (status: response.statusCode, body: _asMap(response.data));
    } on DioException catch (error) {
      throw _toException(error);
    }
  }

  @override
  Future<void> postWithoutResponse(
    String path, {
    Object? data,
    Map<String, String>? headers,
  }) async {
    try {
      await _dio.post<void>(
        path,
        data: data,
        options: Options(headers: headers),
      );
    } on DioException catch (error) {
      throw _toException(error);
    }
  }

  static Map<String, dynamic> _asMap(dynamic value) {
    if (value is! Map) {
      throw const FormatException('API response must be an object.');
    }
    return Map<String, dynamic>.from(value);
  }

  static Exception _toException(DioException error) {
    final response = error.response;
    if (response == null) {
      return const IdentityNetworkException();
    }
    final body = response.data;
    final errorBody = body is Map ? body['error'] : null;
    final values = errorBody is Map
        ? Map<String, dynamic>.from(errorBody)
        : null;
    final code = values?['code'];
    final message = values?['message'];
    return IdentityApiException(
      statusCode: response.statusCode,
      code: code is String ? code : null,
      expectedPartNumber: switch (body) {
        {'expectedPartNumber': final int number} => number,
        _ => null,
      },
      message: message is String ? message : 'Request could not be completed.',
      details: List.unmodifiable([
        if (values?['details'] case final List details)
          for (final detail in details)
            if (detail case {
              'field': final String field,
              'code': final String code,
            })
              ApiFieldError(field: field, code: code),
      ]),
      requestId: values?['requestId'] is String
          ? values!['requestId'] as String
          : response.headers.value('X-Request-Id'),
      retryAfterSeconds: _retryAfterSeconds(
        response.headers.value('Retry-After'),
      ),
    );
  }

  static int? _retryAfterSeconds(String? value) =>
      value == null ? null : int.tryParse(value);
}
