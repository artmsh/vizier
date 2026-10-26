-- Minimal InGame API fixture. Display names deliberately differ from type names.
local function info(rows)
  local t = {}
  for i, r in ipairs(rows) do
    r.Index = i - 1
    r.Hash = 100 + i
    t[r.Index] = r
    for _, key in ipairs({'YieldType', 'ResourceType', 'ImprovementType'}) do
      if r[key] then t[r[key]] = r end
    end
  end
  return setmetatable(t, {__call = function()
    local i = 0
    return function() i = i + 1 return rows[i] end
  end})
end

GameInfo = {
  Yields = info({{YieldType='YIELD_FOOD'}, {YieldType='YIELD_PRODUCTION'}, {YieldType='YIELD_GOLD'},
    {YieldType='YIELD_SCIENCE'}, {YieldType='YIELD_CULTURE'}, {YieldType='YIELD_FAITH'}}),
  Resources = info({
    {ResourceType='RESOURCE_IRON', Name='Iron', ResourceClassType='RESOURCECLASS_STRATEGIC'},
    {ResourceType='RESOURCE_HORSES', Name='Horses', ResourceClassType='RESOURCECLASS_STRATEGIC'},
    {ResourceType='RESOURCE_URANIUM', Name='Uranium', ResourceClassType='RESOURCECLASS_STRATEGIC'},
    {ResourceType='RESOURCE_STONE', Name='Stone', ResourceClassType='RESOURCECLASS_BONUS'}}),
  Improvements = info({{ImprovementType='IMPROVEMENT_MINE', Name='Mine localisée'},
    {ImprovementType='IMPROVEMENT_QUARRY', Name='Carrière'}, {ImprovementType='IMPROVEMENT_FARM', Name='Farm'}}),
  GreatPersonClasses = info({{GreatPersonClassType='GREAT_PERSON_CLASS_SCIENTIST', Name='Great Scientist'},
    {GreatPersonClassType='GREAT_PERSON_CLASS_ENGINEER', Name='Great Engineer'},
    {GreatPersonClassType='GREAT_PERSON_CLASS_PROPHET', Name='Great Prophet'}}),
  Terrains = info({{Name='Grassland'}}), Features={}, Districts={}, Buildings={}, Units={}, Projects={}
}
Locale = {Lookup = function(s) return s end}
Game = {GetLocalPlayer = function() return 0 end, GetCurrentGameTurn = function() return 50 end}
Calendar = {MakeYearStr = function() return '1000 BC' end}
local function config(name)
  return {GetCivilizationShortDescription=function() return name end, GetLeaderName=function() return 'Leader' end}
end
PlayerConfigurations = {[0]=config('Our civilization'), [1]=config('Other civilization')}
local function zero() return 0 end
local treasury = {}
for _, k in ipairs({'GoldBalance', 'GoldYield', 'TotalMaintenance', 'MaintDiscountPerUnit',
  'BuildingMaintenance', 'DistrictMaintenance', 'UnitMaintenance', 'WMDMaintenance'}) do treasury['Get' .. k] = zero end
local city = {GetID=function() return 10 end, GetName=function() return 'Capital' end,
  IsCapital=function() return true end, GetPopulation=function() return 3 end,
  GetX=zero, GetY=zero, GetYield=function(_, y) return y == 1 and 10 or 0 end,
  GetGrowth=function() return {GetTurnsUntilGrowth=zero, GetHousing=function() return 5 end,
    GetAmenities=zero, GetAmenitiesNeeded=zero} end,
  GetDistricts=function() return {GetNumDistricts=zero} end,
  GetBuildQueue=function() return {GetCurrentProductionTypeHash=function() return -1 end,
    GetProductionYield=function() return 10 end, GetSize=zero} end}
local function members(rows)
  return {Members=function() return ipairs(rows) end, GetCount=function() return #rows end}
end
local playerResources = {IsResourceVisible=function(_, hash) return hash ~= 103 end}
Players = {[0] = {GetID=zero, GetCities=function() return members({city}) end,
  GetUnits=function() return members({}) end, GetResources=function() return playerResources end,
  GetTreasury=function() return treasury end,
  GetGreatPeoplePoints=function() return {
    GetPointsTotal=function(_, cl) return ({25.5, 4, 0})[cl+1] end,
    GetPointsPerTurn=function(_, cl) return ({3.5, 1, 0})[cl+1] end} end,
  GetTechs=function() return {GetScienceYield=zero} end,
  GetCulture=function() return {GetCultureYield=zero} end,
  GetReligion=function() return {GetFaithBalance=zero} end,
  GetStats=function() return {GetTourism=zero} end}}
Events = {TreasuryChanged={Add=function() end}, CityMadePurchase={Add=function() end}}
ActivityTypes = {}

-- owner, resource index, improvement index, worked, pillaged, revealed
local plots = {
  {0, 0, 0, true, false, true},   -- owned, worked iron mine
  {0, 3, 1, false, true, true},   -- owned, pillaged quarry
  {0, -1, 2, true, false, true},  -- farm must not enter improvements
  {0, 2, 0, false, false, true},  -- owned mine; uranium still hidden by technology
  {1, 0, 0, false, true, true},   -- discovered foreign iron
  {-1, 1, -1, false, false, true},-- discovered, unclaimed horses
  {-1, 0, -1, false, false, false},-- unrevealed iron
  {-1, 2, -1, false, false, true},-- revealed plot, locked uranium
  {-1, 3, -1, false, false, true} -- bonus resource is not strategic
}
local plotObjects = {}
for i, v in ipairs(plots) do
  plotObjects[i] = {
    GetOwner=function() return v[1] end, GetResourceType=function() return v[2] end,
    GetImprovementType=function() return v[3] end, GetWorkerCount=function() return v[4] and 1 or 0 end,
    IsImprovementPillaged=function() return v[5] end,
    GetX=function() return i end, GetY=function() return 2 end,
    GetFeatureType=function() return -1 end, GetTerrainType=zero, GetDistrictType=function() return -1 end,
    GetYield=function(_, y) return y == 1 and (v[5] and 1 or 3) or 0 end,
    GetAppeal=zero, GetResourceCount=function() return 1 end
  }
end
PlayersVisibility = {[0]={IsRevealed=function(_, i) return plots[i+1][6] end}}
Cities = {GetPlotPurchaseCity=function(pl) return pl:GetOwner() == 0 and city or nil end}
Map = {GetPlotCount=function() return #plots end, GetPlotByIndex=function(i) return plotObjects[i+1] end}
