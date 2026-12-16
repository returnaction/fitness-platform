import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_client.dart';
import '../auth/auth_controller.dart';
import '../auth/auth_repository.dart';
import 'review_models.dart';

final reviewRepositoryProvider = Provider(
  (ref) => ReviewRepository(
    ref.watch(identityApiClientProvider),
    ref.watch(authRepositoryProvider),
  ),
);

class ReviewRepository {
  ReviewRepository(this._api, this._auth);

  static const _path = '/api/v1/moderation/review-cases';
  final IdentityApiClient _api;
  final AuthRepository _auth;

  Future<ReviewPage> list({String? cursor}) async {
    final uri = Uri(
      path: _path,
      queryParameters: cursor == null ? null : {'cursor': cursor},
    );
    return ReviewPage.fromJson(await _get(uri.toString()));
  }

  Future<ReviewCase> detail(String caseId) async {
    final review = ReviewCase.fromJson(await _get('$_path/$caseId'));
    if (review.caseId != caseId) {
      throw const FormatException('Unexpected review case.');
    }
    return review;
  }

  Future<Playback> playback(ReviewCase review) async {
    final uri = Uri(
      path: '/api/v1/video-proof/assets/${review.assetId}/playback',
      queryParameters: {'caseId': review.caseId},
    );
    return Playback.fromJson(await _get(uri.toString()));
  }

  Future<Map<String, dynamic>> _get(String path) =>
      _auth.authenticatedRequest((token) async {
        final response = await _api.getWithStatus(
          path,
          headers: {'Authorization': 'Bearer $token'},
        );
        if (response.status != 200) {
          throw const FormatException('Unexpected review response status.');
        }
        return response.body;
      });

  Future<void> decide(Decision decision) =>
      _auth.authenticatedRequest((token) async {
        final response = await _api.postWithStatus(
          '$_path/${decision.caseId}/decisions',
          headers: {
            'Authorization': 'Bearer $token',
            'Idempotency-Key': decision.key,
          },
          data: decision.toJson(),
        );
        if (response.status != 201) {
          throw const FormatException('Unexpected review decision status.');
        }
        decision.checkReceipt(response.body);
      });
}
