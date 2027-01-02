import 'package:flutter/foundation.dart';

import 'companion_controller.dart';
import 'mtls_client.dart';
import 'paired_tv_store.dart';

/// State & pinned mTLS transport controller for Home Assistant bridge and voice actions.
class SmartHomeController extends ChangeNotifier {
  SmartHomeController({
    required this.store,
    required this.clientFactory,
  });

  final PairedTvStore store;
  final MtlsClientFactory clientFactory;

  SmartHomeConfig config = const SmartHomeConfig();
  bool isBusy = false;
  String? statusMessage;
  String? errorMessage;

  PairedTv? get _activeTv => store.activeTv;

  Future<void> refreshConfig() async {
    final tv = _activeTv;
    if (tv == null) return;
    isBusy = true;
    errorMessage = null;
    statusMessage = 'Loading Smart Home config from ${tv.deviceName}…';
    notifyListeners();

    final client = await clientFactory(tv);
    try {
      config = await client.fetchSmartHomeConfig();
      statusMessage = config.enabled
          ? 'LAN Home Assistant enabled (${config.baseUrl}).'
          : 'LAN Home Assistant bridge is disabled.';
    } on MtlsClientException catch (e) {
      errorMessage = e.message;
      statusMessage = null;
    } finally {
      client.close();
      isBusy = false;
      notifyListeners();
    }
  }

  Future<bool> saveConfig(
    SmartHomeConfig next, {
    String? accessToken,
  }) async {
    final tv = _activeTv;
    if (tv == null) {
      config = next;
      statusMessage = 'Saved locally (pair a TV to sync).';
      notifyListeners();
      return true;
    }
    isBusy = true;
    errorMessage = null;
    statusMessage = 'Saving Smart Home config to ${tv.deviceName}…';
    notifyListeners();

    final client = await clientFactory(tv);
    try {
      config = await client.saveSmartHomeConfig(next, accessToken: accessToken);
      statusMessage = 'Smart Home config saved on ${tv.deviceName}.';
      return true;
    } on MtlsClientException catch (e) {
      errorMessage = e.message;
      statusMessage = null;
      return false;
    } finally {
      client.close();
      isBusy = false;
      notifyListeners();
    }
  }

  Future<void> sendVoiceCommand(String command, {String? arg}) async {
    final tv = _activeTv;
    if (tv == null) return;
    isBusy = true;
    errorMessage = null;
    statusMessage = 'Sending voice command "$command"…';
    notifyListeners();

    final client = await clientFactory(tv);
    try {
      final res = await client.sendVoiceCommand(command, arg: arg);
      if (res.accepted) {
        statusMessage = 'Voice action executed: ${res.action}.';
      } else {
        errorMessage = res.reason ?? 'Voice command denied by TV policy.';
        statusMessage = null;
      }
    } on MtlsClientException catch (e) {
      errorMessage = e.message;
      statusMessage = null;
    } finally {
      client.close();
      isBusy = false;
      notifyListeners();
    }
  }
}
