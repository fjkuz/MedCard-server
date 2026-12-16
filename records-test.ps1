# PowerShell 7. Запускать только с тестовым сервером на порту 18765.
$ErrorActionPreference='Stop'
function Invoke-RecordTest($body,$expected=200,$key=$token,$path='/records') {
    $request=@{Uri="http://127.0.0.1:18765$path";Method='Get';SkipHttpErrorCheck=$true}
    if($key){$request.Headers=@{Authorization="Bearer $key"}}
    if($body){$request.Method='Post';$request.ContentType='application/json; charset=utf-8';$request.Body=$body|ConvertTo-Json}
    $r=Invoke-WebRequest @request
    if($r.StatusCode -ne $expected){throw "$($body.action) expected $expected got $($r.StatusCode)"}
    Write-Host "$path $($body.action) $expected OK"
    return $r.Content|ConvertFrom-Json
}
function New-TestSession {
    (Invoke-RecordTest @{name="Тест";login="qatest$([guid]::NewGuid().ToString() -replace '[^a-f]','')";password=[guid]::NewGuid().ToString()} 201 '' '/auth/register').token
}
$token=New-TestSession
$other=New-TestSession
$past='2026-01-03T08:30'
$future='2099-12-01T10:00'
$null=Invoke-RecordTest $null 401 ''
$null=Invoke-RecordTest @{action='medicine';name=' ';type='test'} 400
$m=(Invoke-RecordTest @{action='medicine';name='Пример';type='Капсулы'}).saved
$null=Invoke-RecordTest @{action='medicine';id=$m;name='Пример 2';type='Капсулы'} 404 $other
$null=Invoke-RecordTest @{action='medicine';id=$m;name='Пример 2';type='Капсулы'}
$i=(Invoke-RecordTest @{action='schedule';id=$m;time=$past;dose='1.25';unit='мг'}).saved
$j=(Invoke-RecordTest @{action='schedule';id=$m;time=$future;dose='1';unit='мг'}).saved
$null=Invoke-RecordTest @{action='mark';id=$j;status='taken'} 404
$null=Invoke-RecordTest @{action='deleteMedicine';id=$m} 409
$null=Invoke-RecordTest @{action='mark';id=$i;status='missed'}
$null=Invoke-RecordTest @{action='mark';id=$i;status='taken'}
$v=(Invoke-RecordTest @{action='visit';specialist='Врач';time=$future}).saved
$null=Invoke-RecordTest @{action='result';status='attended';id=$v} 404
$null=Invoke-RecordTest @{action='visit';specialist='Врач';diagnosis='тест';id=$v;time=$past}
$null=Invoke-RecordTest @{action='result';status='attended';id=$v}
$null=Invoke-RecordTest @{action='deleteVisit';id=$v} 404 $other
$r=Invoke-RecordTest $null 200 $other
if($r.meds.Count + $r.visits.Count + $r.intakes.Count){throw 'isolation'}
$r=Invoke-RecordTest $null
if($r.visits[0].status -ne 'attended' -or $r.intakes[0].status -ne 'taken' -or $r.meds[0].name -ne 'Пример 2'){throw 'persistence'}
$null=Invoke-RecordTest @{action='deleteVisit';id=$v}
$null=Invoke-RecordTest @{action='cancelIntake';id=$i}
$null=Invoke-RecordTest @{action='cancelIntake';id=$j}
$r=Invoke-RecordTest @{action='deleteMedicine';id=$m}
if($r.meds.Count + $r.visits.Count + $r.intakes.Count){throw 'deletion'}
$login='qa'+([guid]::NewGuid().ToString() -replace '[^a-f]','')
$pass=[guid]::NewGuid().ToString()
$token=(Invoke-RecordTest @{login=$login;password=$pass;name='Проверка'} 201 '' '/auth/register').token
$m=(Invoke-RecordTest @{action='medicine';name='Пример';type='Капсулы'}).saved
$i=(Invoke-RecordTest @{action='schedule';id=$m;time=$past;dose=1;unit='мг'}).saved
$r=Invoke-RecordTest @{action='snooze';id=$i}
if(!$r.intakes[0].postponed){throw 'snooze'}
$v=(Invoke-RecordTest @{action='visit';specialist='Врач';time=$future}).saved
$r=Invoke-RecordTest @{action='move';id=$v;time='2099-12-03T11:00'}
if($r.visits[0].status -ne 'moved' -or $r.visits[1].previous -ne $v){throw 'move'}
$foreign=(Invoke-RecordTest @{action='visit';specialist='Врач';time=$future} 200 $other).saved
$null=Invoke-RecordTest @{action='link';id=$i;visitId=$foreign} 404
$r=Invoke-RecordTest @{action='link';id=$i;visitId=$r.saved;note='тест'}
if(!$r.intakes[0].visit){throw 'link'}
$null=Invoke-RecordTest @{action='link';id=$i}
$null=Invoke-RecordTest @{current='wrong';login=$login} 403 $token '/me/credentials'
$null=Invoke-RecordTest @{current=$pass;login=$login+'a';password=$pass+'a'} 204 $token '/me/credentials'
$null=Invoke-RecordTest $null 401
$null=Invoke-RecordTest @{login=$login+'a';password=$pass+'a'} 200 '' '/auth/login'
