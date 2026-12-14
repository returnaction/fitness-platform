// Select the required accounts independently of the observer's binding records.
Set<String> registrationOwners(String scenario, Map fixture) {
  final aliases = switch (scenario) {
    'P09' => ['boris', 'anna'],
    'P14' => ['boris', 'anna', 'p12', 'p13', 'p14'],
    'STRICT' => ['p15', 'strict'],
    'P11' => ['boris'],
    _ => throw const FormatException('Unknown registration scenario'),
  };
  final accounts = fixture['accounts'] as Map;
  final bindings = fixture['bindings'] as Map;
  final owners = aliases
      .map((alias) => accounts[alias])
      .whereType<String>()
      .toSet();
  if (accounts.length != aliases.length ||
      owners.length != aliases.length ||
      bindings.length != aliases.length ||
      !owners.every(bindings.containsKey)) {
    throw const FormatException('Unexpected registration roster');
  }
  return owners;
}
