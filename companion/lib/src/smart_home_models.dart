/// LAN Home Assistant bridge configuration synced with `GET/POST /v1/smarthome/config`.
///
/// Never stores or echoes raw `access_token` values; only tracks [tokenConfigured].
class SmartHomeConfig {
  const SmartHomeConfig({
    this.enabled = false,
    this.baseUrl = '',
    this.tokenConfigured = false,
    this.thermostatEntity = '',
    this.cameraEntities = const <String>[],
  });

  factory SmartHomeConfig.fromJson(Map<String, dynamic> json) {
    final rawCams = json['camera_entities'];
    return SmartHomeConfig(
      enabled: json['enabled'] == true,
      baseUrl: (json['base_url'] as String?) ?? '',
      tokenConfigured: json['token_configured'] == true,
      thermostatEntity: (json['thermostat_entity'] as String?) ?? '',
      cameraEntities: rawCams is List
          ? rawCams.whereType<String>().toList(growable: false)
          : const <String>[],
    );
  }

  final bool enabled;
  final String baseUrl;
  final bool tokenConfigured;
  final String thermostatEntity;
  final List<String> cameraEntities;

  Map<String, dynamic> toSaveJson({String? accessToken}) {
    final token = accessToken?.trim();
    return {
      'enabled': enabled,
      'base_url': baseUrl.trim(),
      if (token != null && token.isNotEmpty) 'access_token': token,
      'thermostat_entity': thermostatEntity.trim(),
      'camera_entities': cameraEntities,
    };
  }
}

/// Result returned by `POST /v1/voice/command`.
class VoiceCommandResult {
  const VoiceCommandResult({
    required this.accepted,
    required this.action,
    this.reason,
  });

  factory VoiceCommandResult.fromJson(Map<String, dynamic> json) =>
      VoiceCommandResult(
        accepted: json['accepted'] == true,
        action: (json['action'] as String?) ?? '',
        reason: json['reason'] as String?,
      );

  final bool accepted;
  final String action;
  final String? reason;
}
