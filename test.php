<?php
header('Content-Type: text/plain');
echo "php ok " . PHP_VERSION . "\n";
echo "curl: " . (function_exists('curl_init') ? 'yes' : 'no') . "\n";
echo "allow_url_fopen: " . (ini_get('allow_url_fopen') ? 'yes' : 'no') . "\n";
$u = 'http://78.154.103.45:12196/api/ping';
if (function_exists('curl_init')) {
  $c = curl_init($u);
  curl_setopt_array($c, [CURLOPT_RETURNTRANSFER => 1, CURLOPT_TIMEOUT => 8]);
  $r = curl_exec($c);
  echo "curl result: " . ($r === false ? curl_error($c) : $r) . "\n";
} elseif (ini_get('allow_url_fopen')) {
  $r = @file_get_contents($u, false, stream_context_create(['http' => ['timeout' => 8]]));
  echo "fopen result: " . ($r === false ? 'failed' : $r) . "\n";
} else {
  echo "no way to call the server from PHP\n";
}
